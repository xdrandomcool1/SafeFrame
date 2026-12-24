package com.childsafety.engine.update

import android.Manifest
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import com.childsafety.engine.BuildConfig
import com.childsafety.engine.ChildSafetyApplication
import com.childsafety.engine.R
import com.childsafety.engine.core.sync.RelayException
import com.childsafety.engine.sync.FamilySync
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/**
 * Self-update from our own relay (docs/OPERATIONS_AND_DEPLOY_GUIDE.md "App updates"). When the app is opened it asks
 * `GET /app/android/latest`; a newer version is downloaded (on Wi-Fi without asking, on mobile
 * data after a tap), checked against the published SHA-256 and the installed app's signing key,
 * then handed to [PackageInstaller].
 *
 * The first self-update shows Android's "Install" dialog (and needs "Install unknown apps" for
 * SafeFrame once). From then on SafeFrame is its own installer of record, so on Android 12+ later
 * updates install without a dialog (USER_ACTION_NOT_REQUIRED).
 *
 * 2.18.1: [UpdateWorker] runs the same check every few hours in the background on an unmetered
 * network, so a phone updates without anyone opening SafeFrame. A check that fails (relay
 * restarting, no network) no longer counts as "up to date" for the next 30 minutes, and the
 * settings have a "Frissítés keresése" link ([checkNow]).
 */
object AppUpdater {

    data class Release(val versionCode: Int, val versionName: String, val sha256: String, val size: Long, val path: String)

    sealed interface State {
        data object Idle : State
        /** Newer version on mobile data: the user decides about the download. */
        data class Available(val release: Release) : State
        data class Downloading(val release: Release, val progress: Float) : State
        /** "Install unknown apps" is off for SafeFrame. */
        data class NeedsPermission(val release: Release) : State
        data class Installing(val release: Release) : State
        /** Downloaded and checked, but the install was cancelled: one tap installs it. */
        data class Ready(val release: Release) : State
        data class Failed(val reason: Reason) : State
        /** 2.18.1: answer to [checkNow] only; the automatic checks stay silent. */
        data object UpToDate : State
    }

    enum class Reason { CHECK, DOWNLOAD, VERIFY, INSTALL }

    private const val CHECK_INTERVAL_MS = 30 * 60_000L
    private const val BACKGROUND_HOURS = 6L
    private const val WORK_NAME = "SafeFrameUpdate"
    private const val NOTIFICATION_ID = 7301

    private val _state = MutableStateFlow<State>(State.Idle)
    val state: StateFlow<State> = _state

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val startLock = Any()
    private var job: Job? = null
    @Volatile
    private var lastCheck = 0L

    /** True while MainActivity is resumed: Android's install dialog may only open then. */
    @Volatile
    var inForeground = false

    private val client by lazy {
        OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .build()
    }

    private val baseUrl get() = BuildConfig.SAFEFRAME_API_BASE_URL.trimEnd('/')
    private val enabled get() = baseUrl.startsWith("https://") || baseUrl.startsWith("http://")

    private fun updatesDir(context: Context) = File(context.cacheDir, "updates").apply { mkdirs() }
    private fun apkFile(context: Context, r: Release) = File(updatesDir(context), "SafeFrame-${r.versionCode}.apk")

    /** Called from MainActivity.onResume: at most every 30 minutes, nothing while busy. */
    fun onAppOpened(context: Context) {
        val app = context.applicationContext
        val current = _state.value
        when {
            // Back from "Install unknown apps": carry on with the install.
            current is State.NeedsPermission -> if (app.packageManager.canRequestPackageInstalls()) install(app, current.release)
            !enabled || System.currentTimeMillis() - lastCheck < CHECK_INTERVAL_MS -> Unit
            else -> start(app, manual = false)
        }
    }

    /** "Frissítés keresése" in the settings: right away, and it says when there is nothing newer. */
    fun checkNow(context: Context) {
        if (enabled) start(context.applicationContext, manual = true)
    }

    /**
     * 2.18.1: the background check, every [BACKGROUND_HOURS] hours on an unmetered network with the
     * battery not low (WorkManager keeps to battery saver and Doze). KEEP: rescheduling on every
     * start does not push the next run further out.
     */
    fun schedule(context: Context) {
        if (!enabled) return
        val request = PeriodicWorkRequestBuilder<UpdateWorker>(BACKGROUND_HOURS, TimeUnit.HOURS)
            .setConstraints(
                Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.UNMETERED)
                    .setRequiresBatteryNotLow(true)
                    .build()
            )
            .build()
        runCatching {
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(WORK_NAME, ExistingPeriodicWorkPolicy.KEEP, request)
        }
    }

    /** From [UpdateWorker]: one check, waited for so WorkManager keeps the process for the download. */
    internal suspend fun checkInBackground(context: Context) {
        if (!enabled) return
        // A dialog the user still has to answer (permission, cancelled install) waits for them.
        when (_state.value) {
            is State.NeedsPermission, is State.Ready, is State.Available -> return
            else -> start(context.applicationContext, manual = false)?.join()
        }
    }

    private fun start(app: Context, manual: Boolean): Job? = synchronized(startLock) {
        if (job?.isActive == true || _state.value is State.Installing) return job
        lastCheck = System.currentTimeMillis()
        scope.launch { check(app, manual) }.also { job = it }
    }

    private suspend fun check(context: Context, manual: Boolean) {
        val release = try {
            fetchLatest()
        } catch (e: Exception) {
            // Relay unreachable: not "up to date", so the next opening asks again.
            lastCheck = 0L
            _state.value = if (manual) State.Failed(Reason.CHECK) else State.Idle
            return
        }
        if (release == null || release.versionCode <= BuildConfig.VERSION_CODE) {
            // Up to date (or this is the new version): old downloads are no longer needed.
            updatesDir(context).listFiles()?.forEach { it.delete() }
            _state.value = if (manual) State.UpToDate else State.Idle
            return
        }
        if (release.size <= 0L || release.sha256.length != 64 || !release.path.startsWith("/")) {
            _state.value = if (manual) State.Failed(Reason.CHECK) else State.Idle
            return
        }
        val file = apkFile(context, release)
        if (file.exists() && file.length() == release.size) {
            // Always verify a cached APK's SHA-256 and signing certificate before installing:
            // cacheDir files may be stale or modified across runs.
            if (verifyFile(context, file, release)) {
                install(context, release)
                return
            }
            file.delete()
        }
        when {
            isMetered(context) -> _state.value = State.Available(release)
            else -> download(context, release)
        }
    }

    /**
     * Paired phones ask with a signed request (FamilySync.api), so the relay can offer a canary
     * build to the phones on its list (docs/OPERATIONS_AND_DEPLOY_GUIDE.md "Canary release"); unpaired phones, and a
     * signed call that fails for any reason but "nothing published", ask unsigned and get stable.
     */
    private fun fetchLatest(): Release? {
        val api = if (FamilySync.isPaired) runCatching { FamilySync.api }.getOrNull() else null
        if (api != null) {
            try {
                return parseRelease(api.call("GET", "/app/android/latest"))
            } catch (e: RelayException) {
                if (e.status == 404) return null
            } catch (_: Exception) {
                // network or JSON trouble: try unsigned below
            }
        }
        val request = Request.Builder().url("$baseUrl/app/android/latest").build()
        client.newCall(request).execute().use { res ->
            // Only 404 means "nothing published"; a 502 while the relay restarts is a failed check.
            if (res.code == 404) return null
            if (!res.isSuccessful) throw java.io.IOException("http ${res.code}")
            return parseRelease(JSONObject(res.body?.string().orEmpty()))
        }
    }

    private fun parseRelease(json: JSONObject) = Release(
        versionCode = json.getInt("versionCode"),
        versionName = json.getString("versionName"),
        sha256 = json.getString("sha256").lowercase(),
        size = json.getLong("size"),
        path = json.getString("path")
    )

    private fun isMetered(context: Context): Boolean =
        (context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager)?.isActiveNetworkMetered ?: true

    /** "Letöltés" on mobile data, or "Telepítés" after a cancelled install. */
    fun accept(context: Context) {
        val app = context.applicationContext
        when (val s = _state.value) {
            is State.Available -> job = scope.launch { download(app, s.release) }
            is State.Ready -> install(app, s.release)
            else -> Unit
        }
    }

    /** "Később": hidden until the next check (next opening after 30 minutes). */
    fun dismiss() {
        job?.cancel()
        _state.value = State.Idle
    }

    fun openInstallPermission(context: Context) {
        val intent = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
        runCatching { context.startActivity(intent) }
    }

    private suspend fun download(context: Context, release: Release) {
        val target = apkFile(context, release)
        val part = File(target.path + ".part")
        _state.value = State.Downloading(release, 0f)
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            val request = Request.Builder().url(baseUrl + release.path).build()
            client.newCall(request).execute().use { res ->
                val body = res.body
                if (!res.isSuccessful || body == null) throw java.io.IOException("http ${res.code}")
                body.byteStream().use { input ->
                    part.outputStream().use { out ->
                        val buf = ByteArray(64 * 1024)
                        var total = 0L
                        var lastShown = -1
                        while (true) {
                            if (!kotlinx.coroutines.currentCoroutineContext().isActive) return
                            val n = input.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                            digest.update(buf, 0, n)
                            total += n
                            if (total > release.size) throw java.io.IOException("too large")
                            val pct = (total * 100 / release.size).toInt()
                            if (pct != lastShown) {
                                lastShown = pct
                                _state.value = State.Downloading(release, pct / 100f)
                            }
                        }
                        if (total != release.size) throw java.io.IOException("short read")
                    }
                }
            }
            val hash = digest.digest().joinToString("") { "%02x".format(it) }
            if (hash != release.sha256 || !signedLikeMe(context, part, release)) {
                part.delete()
                _state.value = State.Failed(Reason.VERIFY)
                return
            }
            if (!part.renameTo(target)) throw java.io.IOException("rename")
            install(context, release)
        } catch (e: java.io.IOException) {
            part.delete()
            if (_state.value is State.Downloading) _state.value = State.Failed(Reason.DOWNLOAD)
        } finally {
            if (!target.exists()) part.delete()
        }
    }

    /**
     * Same package, the promised version, and signed with this app's key. Android would refuse a
     * different key anyway; checking first gives a clear message instead of a failed install.
     */
    private fun signedLikeMe(context: Context, apk: File, release: Release): Boolean {
        val pm = context.packageManager
        @Suppress("DEPRECATION")
        val info = (if (Build.VERSION.SDK_INT >= 33) {
            pm.getPackageArchiveInfo(apk.path, PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES.toLong()))
        } else {
            pm.getPackageArchiveInfo(apk.path, PackageManager.GET_SIGNING_CERTIFICATES)
        }) ?: return false
        if (info.packageName != context.packageName || info.longVersionCode != release.versionCode.toLong()) return false
        // Some builds return no certificates for an archive: the installer still checks the key.
        val signers = info.signingInfo?.apkContentsSigners ?: return true
        return signers.isNotEmpty() && signers.all {
            pm.hasSigningCertificate(context.packageName, it.toByteArray(), PackageManager.CERT_INPUT_RAW_X509)
        }
    }

    /** Verifies SHA-256 and signing certificate of an already-downloaded APK on disk. */
    private fun verifyFile(context: Context, apk: File, release: Release): Boolean {
        val hash = runCatching {
            val digest = MessageDigest.getInstance("SHA-256")
            apk.inputStream().use { input ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    digest.update(buf, 0, n)
                }
            }
            digest.digest().joinToString("") { "%02x".format(it) }
        }.getOrNull() ?: return false
        return hash == release.sha256 && signedLikeMe(context, apk, release)
    }

    private fun install(context: Context, release: Release) {
        if (release.size <= 0L) {
            _state.value = State.Failed(Reason.VERIFY)
            return
        }
        val pm = context.packageManager
        if (!pm.canRequestPackageInstalls()) {
            _state.value = State.NeedsPermission(release)
            return
        }
        val file = apkFile(context, release)
        if (!file.exists() || file.length() != release.size) {
            _state.value = State.Failed(Reason.DOWNLOAD)
            return
        }
        _state.value = State.Installing(release)
        scope.launch {
            try {
                if (!verifyFile(context, file, release)) {
                    file.delete()
                    _state.value = State.Failed(Reason.VERIFY)
                    return@launch
                }
                val installer = pm.packageInstaller
                val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
                    setAppPackageName(context.packageName)
                    setSize(release.size)
                    setInstallReason(PackageManager.INSTALL_REASON_USER)
                    if (Build.VERSION.SDK_INT >= 31) setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
                }
                val sessionId = installer.createSession(params)
                installer.openSession(sessionId).use { session ->
                    session.openWrite("base.apk", 0, release.size).use { out ->
                        file.inputStream().use { it.copyTo(out, 64 * 1024) }
                        session.fsync(out)
                    }
                    val status = PendingIntent.getBroadcast(
                        context, sessionId,
                        Intent(context, InstallResultReceiver::class.java),
                        // Mutable: the installer adds the status extras.
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
                    )
                    session.commit(status.intentSender)
                }
                // From here SafeFrame is replaced and this process ends (InstallResultReceiver
                // hears about a dialog, a cancel or an error).
            } catch (e: Exception) {
                _state.value = State.Failed(Reason.INSTALL)
            }
        }
    }

    /** From [InstallResultReceiver]. */
    internal fun onInstallStatus(context: Context, intent: Intent) {
        val release = (_state.value as? State.Installing)?.release
        when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION")
                val confirm = (if (Build.VERSION.SDK_INT >= 33) {
                    intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                } else {
                    intent.getParcelableExtra(Intent.EXTRA_INTENT)
                }) ?: return
                confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                if (!inForeground || runCatching { context.startActivity(confirm) }.isFailure) notifyConfirm(context, confirm)
            }
            PackageInstaller.STATUS_SUCCESS -> _state.value = State.Idle
            PackageInstaller.STATUS_FAILURE_ABORTED -> _state.value = release?.let { State.Ready(it) } ?: State.Idle
            else -> _state.value = State.Failed(Reason.INSTALL)
        }
    }

    /** The app left the screen before Android's install dialog came up: a tap opens it. */
    private fun notifyConfirm(context: Context, confirm: Intent) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        ChildSafetyApplication.ensureChannel(context)
        val open = PendingIntent.getActivity(
            context, NOTIFICATION_ID, confirm,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val n = NotificationCompat.Builder(context, ChildSafetyApplication.CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_safeframe)
            .setContentTitle(context.getString(R.string.update_notify_title))
            .setContentText(context.getString(R.string.update_notify_text))
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        runCatching { androidx.core.app.NotificationManagerCompat.from(context).notify(NOTIFICATION_ID, n) }
    }
}
