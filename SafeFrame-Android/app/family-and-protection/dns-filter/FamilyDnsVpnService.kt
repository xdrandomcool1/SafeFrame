package com.childsafety.engine.dns

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.childsafety.engine.MainActivity
import com.childsafety.engine.R
import com.childsafety.engine.family.DeviceRole
import com.childsafety.engine.family.FamilyStore
import com.childsafety.engine.family.Severity
import com.childsafety.engine.family.SignalCategory
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Family DNS filter on the child's phone (2.6.0): a VPN that carries only DNS. The tunnel claims
 * one virtual DNS server ([DNS_ADDRESS]) and routes only that address, so every other packet
 * stays on the normal network, untouched and unseen. Each lookup is forwarded as-is to the
 * parent's chosen family resolver ([DnsProvider]) on a socket outside the tunnel, and the answer
 * is written back. Nothing is logged or stored.
 *
 * 2.10.1: the tunnel is deliberately DNS-only. There is no `addRoute("0.0.0.0", 0)` and no
 * `addAllowedApplication`, so the system sends only the lookups for [DNS_ADDRESS] into the tunnel;
 * web traffic never passes through this process.
 *
 * Limits (docs/OPERATIONS_AND_DEPLOY_GUIDE.md "Family DNS"): apps with their own DNS-over-HTTPS (some browsers' "secure
 * DNS") and the system's strict Private DNS bypass it; only one VPN can run at a time.
 */
class FamilyDnsService : VpnService() {
    private var tun: ParcelFileDescriptor? = null
    private var reader: Thread? = null
    private val workers = Executors.newFixedThreadPool(4) { r -> Thread(r, "SafeFrame-Dns").apply { isDaemon = true } }
    private val rxScratch = ThreadLocal.withInitial { ByteArray(MAX_ANSWER) }
    private val txScratch = ThreadLocal.withInitial { ByteArray(28 + MAX_ANSWER) }
    @Volatile private var intentionalStop = false

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // 3.7.10: promote to foreground right away so startForegroundService() from BootReceiver,
        // WatchdogWorker or ServiceRestartReceiver works reliably on Android 10–16 without hitting
        // BackgroundServiceStartNotAllowedException or ForegroundServiceDidNotStartInTimeException.
        startInForeground()
        if (intent?.action == ACTION_STOP) {
            intentionalStop = true
            shutdown()
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }
        FamilyStore.init(this)
        val provider = DnsProvider.from(FamilyStore.state.value.protection.familyDns)
        if (provider == null || FamilyStore.state.value.role != DeviceRole.CHILD) {
            intentionalStop = true
            shutdown()
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }
        intentionalStop = false
        if (tunnelUp && provider == activeProvider) return START_STICKY
        shutdown()
        start(provider)
        // Consent was taken away while we were not looking: no tunnel, so nothing to keep alive.
        if (!tunnelUp) {
            intentionalStop = true
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    private fun startInForeground() {
        val nm = getSystemService(NotificationManager::class.java)
        nm?.createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.dns_service_channel), NotificationManager.IMPORTANCE_MIN).apply {
                setShowBadge(false)
            }
        )
        val open = PendingIntent.getActivity(
            this, NOTIFICATION_ID, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        val notification = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_safeframe)
            .setContentTitle(getString(R.string.dns_service_title))
            .setContentText(getString(R.string.dns_service_text))
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .build()
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun start(provider: DnsProvider) {
        val pfd = try {
            Builder()
                .setSession("SafeFrame")
                .addAddress(TUN_ADDRESS, 32)
                // Only this one address is routed: name lookups. General traffic stays outside.
                .addDnsServer(DNS_ADDRESS)
                .addRoute(DNS_ADDRESS, 32)
                .setBlocking(true)
                .establish()
        } catch (_: Exception) {
            null
        } ?: return
        tun = pfd
        activeProvider = provider
        markRunning(true)
        val upstream = provider.servers.map { InetAddress.getByName(it) }
        reader = Thread({ loop(pfd, upstream) }, "SafeFrame-DnsTun").apply { isDaemon = true; start() }
    }

    private fun loop(pfd: ParcelFileDescriptor, upstream: List<InetAddress>) {
        val input = FileInputStream(pfd.fileDescriptor)
        val output = FileOutputStream(pfd.fileDescriptor)
        val dnsIp = DnsPacket.ipv4(DNS_ADDRESS)
        val buf = ByteArray(MTU)
        while (tunnelUp) {
            val n = try { input.read(buf) } catch (_: Exception) { -1 }
            if (n < 0) break
            val udp = DnsPacket.parse(buf, n) ?: continue
            if (udp.dstIp != dnsIp || udp.dstPort != DnsPacket.DNS_PORT || udp.payloadLength <= 0) continue
            val query = buf.copyOfRange(udp.payloadOffset, udp.payloadOffset + udp.payloadLength)
            try {
                workers.execute { answer(output, upstream, query, udp) }
            } catch (_: java.util.concurrent.RejectedExecutionException) {
                break
            }
        }
        // The tunnel ended under us (closed, revoked, an I/O error): never report a dead filter as on.
        if (tunnelUp) {
            shutdown()
            stopSelf()
        }
    }

    /** One lookup: the first resolver, then the second on timeout; the answer back into the tunnel. */
    private fun answer(output: FileOutputStream, upstream: List<InetAddress>, query: ByteArray, from: DnsPacket.Udp) {
        for (server in upstream) {
            try {
                val answered = DatagramSocket().use { socket ->
                    // Outside the tunnel: the lookup goes to the resolver over the real network.
                    // A transient protect() failure must not abort both resolvers: try the next.
                    if (!protect(socket)) return@use false
                    socket.soTimeout = TIMEOUT_MS
                    socket.send(DatagramPacket(query, query.size, server, DnsPacket.DNS_PORT))
                    val response = rxScratch.get()!!
                    val packet = DatagramPacket(response, response.size)
                    socket.receive(packet)
                    val out = txScratch.get()!!
                    val len = DnsPacket.build(out, from.dstIp, from.dstPort, from.srcIp, from.srcPort, response, packet.length)
                    synchronized(output) { output.write(out, 0, len) }
                    true
                }
                if (answered) return
            } catch (_: Exception) {
                // next server
            }
        }
    }

    private fun shutdown() {
        markRunning(false)
        activeProvider = null
        try { tun?.close() } catch (_: Exception) {}
        tun = null
        reader?.interrupt()
        reader = null
    }

    override fun onRevoke() {
        // The consent was taken away (by the person holding the phone, or by another VPN app).
        // Clear the setting, so the screens show the filter as off instead of on-but-dead, and
        // tell the parent like a stopped protection. A newer parent setting asks for consent again.
        intentionalStop = true
        FamilyStore.init(this)
        if (DnsProvider.from(FamilyStore.state.value.protection.familyDns) != null) {
            FamilyStore.update { it.copy(protection = it.protection.copy(familyDns = "")) }
            FamilyStore.recordSignal(SignalCategory.PROTECTION_OFF, Severity.MEDIUM)
        }
        DnsConsent.cancel(this)
        shutdown()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        if (!intentionalStop && shouldRun(applicationContext)) {
            com.childsafety.engine.service.ProtectionKeepAlive.scheduleImmediateRestart(applicationContext)
        }
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        shutdown()
        workers.shutdownNow()
        try { workers.awaitTermination(1, TimeUnit.SECONDS) } catch (_: InterruptedException) {}
        if (!intentionalStop && shouldRun(applicationContext)) {
            com.childsafety.engine.service.ProtectionKeepAlive.scheduleImmediateRestart(applicationContext)
        }
        super.onDestroy()
    }

    companion object {
        const val ACTION_STOP = "com.childsafety.engine.dns.STOP"
        private const val CHANNEL = "safeframe_dns"
        private const val NOTIFICATION_ID = 4215

        /** Whether a tunnel is up in this process (cheap check; the UI uses [runningFlow]). */
        @Volatile var isRunning = false
            private set
        /** The same fact for the UI: it must show what runs, not what was asked for. */
        private val _running = MutableStateFlow(false)
        val runningFlow: StateFlow<Boolean> = _running

        /** Which provider the live tunnel forwards to; null while nothing runs. */
        @Volatile private var activeProvider: DnsProvider? = null
        /** Whether this process has a tunnel open. */
        @Volatile private var tunnelUp = false

        /** Private, link-local-like addresses only this tunnel uses. */
        const val TUN_ADDRESS = "10.111.222.1"
        const val DNS_ADDRESS = "10.111.222.2"
        private const val MTU = 1500
        private const val MAX_ANSWER = 4096
        private const val TIMEOUT_MS = 3_000

        private fun markRunning(value: Boolean) {
            tunnelUp = value
            isRunning = value
            _running.value = value
        }

        fun shouldRun(context: Context): Boolean {
            val app = context.applicationContext
            FamilyStore.init(app)
            val s = FamilyStore.state.value
            return s.onboarded && s.role == DeviceRole.CHILD && DnsProvider.from(s.protection.familyDns) != null
        }

        /** Starts, switches or stops the filter for the current setting; asks for consent when needed. */
        fun apply(context: Context) {
            val app = context.applicationContext
            FamilyStore.init(app)
            val s = FamilyStore.state.value
            val provider = DnsProvider.from(s.protection.familyDns)
            if (s.role != DeviceRole.CHILD || !s.onboarded || provider == null) {
                // Off (or not a child phone): close the tunnel for good.
                runCatching { app.stopService(Intent(app, FamilyDnsService::class.java)) }
                DnsConsent.cancel(app)
                return
            }
            if (tunnelUp && activeProvider == provider) return
            if (DnsConsent.needsConsent(app)) {
                DnsConsent.remind(app)
                return
            }
            // 3.7.10: start as a foreground service so boot, unlock and background watchdog starts
            // succeed on Android 10–16 instead of throwing BackgroundServiceStartNotAllowedException.
            val started = runCatching {
                ContextCompat.startForegroundService(app, Intent(app, FamilyDnsService::class.java))
            }.isSuccess
            if (!started) DnsConsent.remind(app)
        }
    }
}
