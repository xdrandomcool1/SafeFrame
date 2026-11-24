package com.childsafety.engine.dns

import android.content.Context
import android.content.Intent
import android.net.VpnService
import android.os.ParcelFileDescriptor
import com.childsafety.engine.family.DeviceRole
import com.childsafety.engine.family.FamilyStore
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Family DNS filter on the child's phone (2.6.0): a VPN that carries only DNS. The tunnel claims
 * one virtual DNS server ([DNS_ADDRESS]) and routes only that address, so every other packet
 * stays on the normal network, untouched and unseen. Each lookup is forwarded as-is to the
 * parent's chosen family resolver ([DnsProvider]) on a socket outside the tunnel, and the answer
 * is written back. Nothing is logged or stored.
 *
 * Limits (docs/RUNBOOK.md "Family DNS"): apps with their own DNS-over-HTTPS (some browsers' "secure
 * DNS") and the system's strict Private DNS bypass it; only one VPN can run at a time.
 */
class FamilyDnsService : VpnService() {
    @Volatile private var tun: ParcelFileDescriptor? = null
    @Volatile private var running = false
    private var reader: Thread? = null
    private val workers = Executors.newFixedThreadPool(4) { r -> Thread(r, "SafeFrame-Dns").apply { isDaemon = true } }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            shutdown()
            stopSelf()
            return START_NOT_STICKY
        }
        FamilyStore.init(this)
        val provider = DnsProvider.from(FamilyStore.state.value.protection.familyDns)
        if (provider == null || FamilyStore.state.value.role != DeviceRole.CHILD) {
            shutdown()
            stopSelf()
            return START_NOT_STICKY
        }
        if (running && provider == activeProvider) return START_STICKY
        shutdown()
        start(provider)
        return START_STICKY
    }

    @Volatile private var activeProvider: DnsProvider? = null

    private fun start(provider: DnsProvider) {
        val pfd = try {
            Builder()
                .setSession("SafeFrame")
                .addAddress(TUN_ADDRESS, 32)
                .addDnsServer(DNS_ADDRESS)
                .addRoute(DNS_ADDRESS, 32)
                .setBlocking(true)
                .establish()
        } catch (_: Exception) {
            null
        } ?: return
        tun = pfd
        activeProvider = provider
        running = true
        isRunning = true
        val upstream = provider.servers.map { InetAddress.getByName(it) }
        reader = Thread({ loop(pfd, upstream) }, "SafeFrame-DnsTun").apply { isDaemon = true; start() }
    }

    private fun loop(pfd: ParcelFileDescriptor, upstream: List<InetAddress>) {
        val input = FileInputStream(pfd.fileDescriptor)
        val output = FileOutputStream(pfd.fileDescriptor)
        val dnsIp = DnsPacket.ipv4(DNS_ADDRESS)
        val buf = ByteArray(MTU)
        while (running) {
            val n = try { input.read(buf) } catch (_: Exception) { -1 }
            if (n < 0) break
            val udp = DnsPacket.parse(buf, n) ?: continue
            if (udp.dstIp != dnsIp || udp.dstPort != DnsPacket.DNS_PORT || udp.payloadLength <= 0) continue
            val query = buf.copyOfRange(udp.payloadOffset, udp.payloadOffset + udp.payloadLength)
            workers.execute { answer(output, upstream, query, udp) }
        }
    }

    /** One lookup: the first resolver, then the second on timeout; the answer back into the tunnel. */
    private fun answer(output: FileOutputStream, upstream: List<InetAddress>, query: ByteArray, from: DnsPacket.Udp) {
        for (server in upstream) {
            try {
                DatagramSocket().use { socket ->
                    // Outside the tunnel: the lookup goes to the resolver over the real network.
                    if (!protect(socket)) return
                    socket.soTimeout = TIMEOUT_MS
                    socket.send(DatagramPacket(query, query.size, server, DnsPacket.DNS_PORT))
                    val response = ByteArray(MAX_ANSWER)
                    val packet = DatagramPacket(response, response.size)
                    socket.receive(packet)
                    val out = ByteArray(28 + packet.length)
                    val len = DnsPacket.build(out, from.dstIp, from.dstPort, from.srcIp, from.srcPort, response, packet.length)
                    synchronized(output) { output.write(out, 0, len) }
                }
                return
            } catch (_: Exception) {
                // next server
            }
        }
    }

    private fun shutdown() {
        running = false
        isRunning = false
        activeProvider = null
        try { tun?.close() } catch (_: Exception) {}
        tun = null
        reader?.interrupt()
        reader = null
    }

    override fun onRevoke() {
        // The child (or another VPN) turned it off: tell the parent like a stopped protection.
        if (DnsProvider.from(FamilyStore.state.value.protection.familyDns) != null) {
            FamilyStore.recordSignal(com.childsafety.engine.family.SignalCategory.PROTECTION_OFF, com.childsafety.engine.family.Severity.MEDIUM)
        }
        shutdown()
        stopSelf()
    }

    override fun onDestroy() {
        shutdown()
        workers.shutdownNow()
        try { workers.awaitTermination(1, TimeUnit.SECONDS) } catch (_: InterruptedException) {}
        super.onDestroy()
    }

    companion object {
        const val ACTION_STOP = "com.childsafety.engine.dns.STOP"

        /** The tunnel is up (for the heartbeat). */
        @Volatile var isRunning = false
            private set
        /** Private, link-local-like addresses only this tunnel uses. */
        const val TUN_ADDRESS = "10.111.222.1"
        const val DNS_ADDRESS = "10.111.222.2"
        private const val MTU = 1500
        private const val MAX_ANSWER = 4096
        private const val TIMEOUT_MS = 3_000

        /** Starts, switches or stops the filter for the current setting; asks for consent when needed. */
        fun apply(context: Context) {
            val app = context.applicationContext
            FamilyStore.init(app)
            val s = FamilyStore.state.value
            val provider = DnsProvider.from(s.protection.familyDns)
            if (s.role != DeviceRole.CHILD || !s.onboarded || provider == null) {
                runCatching { app.startService(Intent(app, FamilyDnsService::class.java).setAction(ACTION_STOP)) }
                return
            }
            if (prepare(app) != null) {
                DnsConsent.remind(app)
                return
            }
            runCatching { app.startService(Intent(app, FamilyDnsService::class.java)) }
        }
    }
}
