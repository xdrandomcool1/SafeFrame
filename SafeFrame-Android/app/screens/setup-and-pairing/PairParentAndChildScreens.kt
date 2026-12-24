package com.childsafety.engine.ui.pairing

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.QrCode2
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.childsafety.engine.R
import com.childsafety.engine.core.sync.ChildPairing
import com.childsafety.engine.core.sync.FamilySecrets
import com.childsafety.engine.core.sync.PairingInvite
import com.childsafety.engine.core.sync.PairingProblem
import com.childsafety.engine.core.sync.ParentPairing
import com.childsafety.engine.core.sync.RelayException
import com.childsafety.engine.family.DeviceRole
import com.childsafety.engine.family.FamilyStore
import com.childsafety.engine.sync.FamilySync
import com.childsafety.engine.sync.ParentAccount
import com.childsafety.engine.sync.ParentProfile
import com.childsafety.engine.ui.AppActions
import com.childsafety.engine.ui.components.CapsuleButton
import com.childsafety.engine.ui.components.PIN_LENGTH
import com.childsafety.engine.ui.components.PinPad
import com.childsafety.engine.ui.components.PrimaryButton
import com.childsafety.engine.ui.components.SecondaryButton
import com.childsafety.engine.ui.components.SettlingDots
import com.childsafety.engine.ui.components.SetupPage
import com.childsafety.engine.ui.components.SetupProgress
import com.childsafety.engine.ui.components.SuccessMark
import com.childsafety.engine.ui.components.entrance
import com.childsafety.engine.ui.components.rememberReduceMotion
import com.childsafety.engine.ui.theme.ScreenBackground
import com.childsafety.engine.ui.theme.Sf
import com.childsafety.engine.ui.theme.SfIcons
import com.childsafety.engine.ui.theme.SfPalette
import com.childsafety.engine.ui.theme.paper
import com.childsafety.engine.ui.theme.surface
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.common.InputImage
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import java.util.concurrent.Executors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** A pairing link opened from a message, waiting for the parent's pairing screen. */
object PendingInvite {
    val flow = kotlinx.coroutines.flow.MutableStateFlow<PairingInvite?>(null)
    var value: PairingInvite?
        get() = flow.value
        set(v) { flow.value = v }
}

/** Why a pairing step failed, in words a parent can act on (same cases as the iOS app). */
@Composable
private fun failureMessage(e: Throwable?): String {
    if (e is PairingProblem) {
        return stringResource(
            when (e.reason) {
                PairingProblem.Reason.RELAY_TOO_OLD -> R.string.pairing_err_relay_old
                PairingProblem.Reason.CHILD_APP_TOO_OLD -> R.string.pairing_err_child_old
                PairingProblem.Reason.PIN_NOT_VERIFIED -> R.string.pairing_err_pin_unverified
                PairingProblem.Reason.QR_KEY_MISMATCH -> R.string.pairing_qr_mismatch
                PairingProblem.Reason.RELAY_TOO_OLD_FOR_CHILDREN -> R.string.kids18_err_relay_old
            }
        )
    }
    if (e is RelayException && e.code == "pin_locked") {
        val minutes = ((e.retryAfterSeconds.coerceAtLeast(60) + 59) / 60).toInt()
        return stringResource(R.string.pairing_pin_locked, minutes)
    }
    if (e is RelayException && e.code == "wrong_pin") return stringResource(R.string.pairing_pin_wrong_left, e.attemptsLeft.coerceAtLeast(0))
    if (e is RelayException && e.code == "too_many_children") {
        return stringResource(R.string.kids18_full, com.childsafety.engine.core.sync.Household.MAX_CHILDREN)
    }
    return stringResource(
        when {
            e is RelayException && e.code == "rate_limited" -> R.string.pairing_err_rate
            e is RelayException && e.code == "already_claimed" -> R.string.pairing_err_claimed
            e is RelayException && e.code == "self_pairing" -> R.string.pairing_err_self
            e is RelayException && e.code == "child_app_too_old" -> R.string.pairing_err_child_old
            e is RelayException && (e.code == "pin_required" || e.code == "app_update_required") -> R.string.pairing_err_update
            e is RelayException && (e.status == 404 || e.status == 410 || e.code == "wrong_code" || e.code.startsWith("pairing_")) -> R.string.pairing_err_expired
            e is RelayException -> R.string.pairing_parent_failed
            e is NoPinYet -> R.string.pairing_no_pin
            e is NoServer -> R.string.pairing_no_server
            e?.message?.contains("mismatch") == true -> R.string.pairing_qr_mismatch
            else -> R.string.pairing_failed
        }
    )
}

/** The child's phone has no parent PIN yet (setup interrupted before the PIN step, or wiped). */
private class NoPinYet : Exception("no pin")

/** This build has no relay address (FamilySync.api is null). */
private class NoServer : Exception("no server")

/** Where the child's pairing screen is: the QR flow, or the PIN detour (change / forgot). */
private enum class PinDetour { NONE, UNLOCK, CHANGE }

/**
 * Child's phone (Figma iOS 8:219): QR + code → the parent types the family PIN on their phone (the
 * relay and this phone both check it) → four emoji → "Egyezik" → connected. The PIN itself was set
 * here during setup (2.15.0); nothing is typed on this phone any more.
 */
@Composable
fun ChildPairingScreen(actions: AppActions, onClose: () -> Unit, closable: Boolean = true) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var attempt by remember { mutableIntStateOf(0) }
    var invite by remember { mutableStateOf<PairingInvite?>(null) }
    var emoji by remember { mutableStateOf<List<String>?>(null) }
    var step by remember { mutableStateOf(Step.QR) }
    var failure by remember { mutableStateOf<Throwable?>(null) }
    var failed by remember { mutableStateOf(false) }
    var confirming by remember { mutableStateOf(false) }
    var detour by remember { mutableStateOf(PinDetour.NONE) }
    var session by remember { mutableStateOf<ChildPairing?>(null) }
    val noServer = FamilySync.api == null
    fun restart() { invite = null; emoji = null; failure = null; failed = false; confirming = false; step = Step.QR; session = null; attempt++ }
    val haptics = com.childsafety.engine.ui.rememberHaptics()
    LaunchedEffect(step) {
        when (step) {
            Step.COMPARE -> haptics.tick()
            Step.DONE -> haptics.success()
            else -> Unit
        }
    }
    LaunchedEffect(failed) { if (failed) haptics.reject() }

    // The PIN detour: change the PIN (it must be the family PIN), or recover a forgotten one. Both
    // end with a fresh QR code, whose PIN check is made from the new PIN.
    when (detour) {
        PinDetour.UNLOCK -> {
            ScreenBackground {
                androidx.activity.compose.BackHandler { detour = PinDetour.NONE }
                com.childsafety.engine.ui.parent.ParentUnlockScreen(
                    actions = actions,
                    onUnlocked = { detour = PinDetour.CHANGE },
                    onCancel = { detour = PinDetour.NONE },
                    onRecoveredWithNewPin = { detour = PinDetour.NONE; restart() }
                )
            }
            return
        }
        PinDetour.CHANGE -> {
            ScreenBackground {
                com.childsafety.engine.ui.parent.ChangePinScreen(actions, onDone = { detour = PinDetour.NONE; restart() }, backLabel = null)
            }
            return
        }
        PinDetour.NONE -> Unit
    }

    LaunchedEffect(attempt) {
        val api = FamilySync.api ?: run { failed = true; return@LaunchedEffect }
        // The PIN record comes from the Keystore and the session from the relay: off the main thread.
        val started = withContext(Dispatchers.IO) {
            runCatching {
                FamilySync.register()
                val record = com.childsafety.engine.security.ParentalSecurityManager(context.applicationContext).pairingRecord() ?: throw NoPinYet()
                ChildPairing(api, FamilySync.identity, FamilySync.family, record).also { it.start() }
            }
        }
        val s = started.getOrElse { failure = it; failed = true; return@LaunchedEffect }
        session = s
        invite = s.invite
        var misses = 0
        while (step == Step.QR) {
            delay(2000)
            val r = withContext(Dispatchers.IO) { runCatching { s.poll() } }
            r.onSuccess { e -> misses = 0; if (e != null) { emoji = e; step = Step.COMPARE } }
            r.onFailure {
                // An expired code never comes back, a claim without a valid PIN proof is refused at
                // once; a flaky network gets a few more tries.
                val gone = it is PairingProblem || it is RelayException && (it.status == 404 || it.status == 410)
                if (gone || ++misses >= 5) { failure = it; failed = true; invite = null; return@LaunchedEffect }
            }
        }
    }

    val showFailure = failed && step == Step.QR
    PairingFrame(
        title = stringResource(if (step == Step.COMPARE) R.string.pairing_compare_child else R.string.pairing_title),
        body = when (step) {
            Step.QR -> stringResource(R.string.pairing_child_body)
            Step.COMPARE -> stringResource(R.string.pairing_compare_body)
            Step.DONE -> null
        },
        index = if (step == Step.QR) 1 else 2, count = 2,
        onClose = onClose, closable = closable,
        bottom = when {
            step == Step.COMPARE -> ({
                PrimaryButton(stringResource(R.string.pairing_match), icon = SfIcons.Check, onClick = {
                    if (confirming) return@PrimaryButton
                    confirming = true
                    scope.launch {
                        // The parent already proved the family PIN (relay + this phone checked it).
                        val secrets = withContext(Dispatchers.IO) { runCatching { session?.confirm() } }
                        val family = secrets.getOrNull()
                        if (family == null) {
                            failure = secrets.exceptionOrNull(); failed = true; confirming = false
                            step = Step.QR; invite = null
                            return@launch
                        }
                        step = Step.DONE
                        FamilySync.savePairing(family)
                        com.childsafety.engine.location.LocationReporter.start(context)
                        // Same PIN on both phones already; the record keeps later changes in sync.
                        withContext(Dispatchers.IO) { com.childsafety.engine.sync.PinSync.send(context, newest = false) }
                    }
                })
                SecondaryButton(stringResource(R.string.pairing_no_match), onClick = { restart() })
            })
            showFailure -> ({
                if (failure is NoPinYet) {
                    PrimaryButton(stringResource(R.string.pairing_set_pin), onClick = { detour = PinDetour.CHANGE })
                } else {
                    PrimaryButton(stringResource(R.string.pairing_new_code), onClick = { restart() })
                    SecondaryButton(stringResource(R.string.pairing_change_pin), onClick = { detour = PinDetour.UNLOCK }, color = Sf.colors.secondary)
                }
            })
            step == Step.QR -> ({
                invite?.let { inv ->
                    // Without a camera: send the link to the parent phone (any messenger) and paste it there.
                    CapsuleButton(stringResource(R.string.pairing_send_link), onClick = {
                        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, inv.toUri())
                        runCatching { context.startActivity(Intent.createChooser(send, null)) }
                    }, modifier = Modifier.fillMaxWidth(), icon = SfIcons.Send)
                }
                // A forgotten PIN, or a PIN that differs from the family's: fix it here, then a new code.
                SecondaryButton(stringResource(R.string.pairing_change_pin), onClick = { detour = PinDetour.UNLOCK }, color = Sf.colors.secondary)
            })
            else -> null
        }
    ) {
        when (step) {
            Step.QR -> if (showFailure) {
                Notice(if (noServer) stringResource(R.string.pairing_no_server) else failureMessage(failure))
            } else {
                val qr = remember(invite) { invite?.let { qrBitmap(it.toUri()) } }
                // 3.7.7: bigger, plain code (no logo over the middle) so it scans from a distance
                // and at an angle. The 6-digit code is no longer shown: no parent app has a place
                // to type it, it is inside the QR code.
                // 4.0.8: quiet zone >= 4 modules (ZXing spec). 41 modules in 224 dp = 5.46 dp/module;
                // 28 dp padding = 5.1 modules of white on every side. The card itself is plain white and
                // larger than that box, so its rounded corners never cut into the quiet zone.
                Box(
                    Modifier.fillMaxWidth().entrance().clip(Sf.cardShape).background(Color.White).padding(vertical = 12.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Box(Modifier.size(280.dp), contentAlignment = Alignment.Center) {
                        if (qr != null) {
                            Image(
                                qr.asImageBitmap(), contentDescription = stringResource(R.string.pairing_qr_a11y),
                                filterQuality = FilterQuality.None,
                                modifier = Modifier.fillMaxSize().background(Color.White).padding(28.dp)
                            )
                        } else {
                            SettlingDots(color = SfPalette.Sage)
                        }
                    }
                }
                Spacer(Modifier.height(14.dp))
                Body(stringResource(R.string.pairing_code_rules), small = true)
            }
            Step.COMPARE -> EmojiCode(emoji.orEmpty())
            Step.DONE -> Done(onClose)
        }
    }
}

/** The parent's phone: where it is in the flow. */
private enum class ParentStep { GOOGLE, SCAN, PIN, CLAIMING, EMOJI, PROFILE, DONE }

/**
 * Parent phone: mandatory Google → scan the QR (or paste the link) → type the family PIN set on
 * the child's phone (checked by the relay with a wrong-PIN limit, and again by the child) → emoji
 * confirmation → the parent's OWN name → personalized welcome → Limits review → app. This phone
 * then holds the same PIN; an already completed profile skips the post-pairing onboarding.
 */
@Composable
fun ParentPairingScreen(onClose: () -> Unit, closable: Boolean = true) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var hasCamera by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
    }
    // 4.0.8: once the system dialog was shown and denied, offer the app-settings deeplink (the
    // iOS parent does the same, AGENTS.md rule 29) – "don't ask again" leaves no other way back.
    var cameraAsked by remember { mutableStateOf(false) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        hasCamera = it
        if (!it) cameraAsked = true
    }
    remember {
        ParentAccount.load(context)
        ParentProfile.load(context)
    }
    val accountStatus by ParentAccount.status.collectAsStateWithLifecycle()
    var step by remember {
        mutableStateOf(if (accountStatus.signedIn) ParentStep.SCAN else ParentStep.GOOGLE)
    }
    var emoji by remember { mutableStateOf<List<String>?>(null) }
    var failure by remember { mutableStateOf<Throwable?>(null) }
    var failed by remember { mutableStateOf(false) }
    var scanned by remember { mutableStateOf<PairingInvite?>(null) }
    var session by remember { mutableStateOf<ParentPairing?>(null) }
    var attemptsLeft by remember { mutableIntStateOf(-1) }
    // The typed PIN lives only in memory (never in saved state) and is dropped once paired.
    var pin by remember { mutableStateOf("") }
    var provenPin by remember { mutableStateOf<String?>(null) }
    var pinMessage by remember { mutableStateOf<String?>(null) }
    var pinErrors by remember { mutableIntStateOf(0) }
    // The scanner reports the same code many times a second: one claim per code, and a failed
    // code is not tried again (that flood used to hit the relay's rate limit).
    var rejected by remember { mutableStateOf(setOf<String>()) }
    var pasteHint by remember { mutableStateOf(false) }
    // 4.0.8: emoji-wait network resilience – exponential backoff, then an honest error with retry
    // instead of an infinite silent 2 s poll.
    var emojiPollError by remember { mutableStateOf(false) }
    var emojiPollRetry by remember { mutableIntStateOf(0) }
    val notFamilyPin = stringResource(R.string.pairing_pin_not_family)
    val childDiffers = stringResource(R.string.pairing_pin_child_differs)
    val wrongLeftFormat = stringResource(R.string.pairing_pin_wrong_left)

    fun fail(e: Throwable?) {
        failure = e; failed = e != null
        scanned?.let { rejected = rejected + it.sid }
        scanned = null; session = null; attemptsLeft = -1; pin = ""; provenPin = null; pinMessage = null
        step = if (ParentAccount.status.value.signedIn) ParentStep.SCAN else ParentStep.GOOGLE
    }

    LaunchedEffect(step) {
        if (step == ParentStep.SCAN && !hasCamera) launcher.launch(Manifest.permission.CAMERA)
    }
    LaunchedEffect(accountStatus.signedIn) {
        if (accountStatus.signedIn && step == ParentStep.GOOGLE) step = ParentStep.SCAN
    }
    // A tapped pairing link counts like a scanned QR code, but is kept while Google is pending.
    val linked by PendingInvite.flow.collectAsState()
    LaunchedEffect(linked, step, scanned) {
        val invite = linked ?: return@LaunchedEffect
        if (step != ParentStep.SCAN) return@LaunchedEffect
        when (pendingInviteDecision(step == ParentStep.SCAN, scanned?.sid, rejected, invite.sid)) {
            PendingInviteDecision.KEEP -> Unit
            PendingInviteDecision.CLEAR -> PendingInvite.value = null
            PendingInviteDecision.ACCEPT -> {
                PendingInvite.value = null
                scanned = invite
            }
        }
    }
    // Scanned: check the code and fetch the child's PIN parameters, then ask for the PIN.
    LaunchedEffect(scanned) {
        val invite = scanned ?: return@LaunchedEffect
        if (!accountStatus.signedIn) {
            scanned = null
            step = ParentStep.GOOGLE
            return@LaunchedEffect
        }
        // 3.7.7: without a configured relay this used to spin forever after the scan.
        val api = FamilySync.api ?: run { fail(NoServer()); return@LaunchedEffect }
        failed = false
        // 2.18.0: every child gets a family (and key) of its own (docs/PAIRING_PROTOCOL.md §3).
        val p = ParentPairing(api, FamilySync.identity, FamilySync.family, newFamily = true)
        val result = withContext(Dispatchers.IO) { runCatching { FamilySync.register(); p.prepare(invite) } }
        val ch = result.getOrElse { fail(it); return@LaunchedEffect }
        session = p
        attemptsLeft = ch.attemptsLeft
        step = ParentStep.PIN
    }
    // Paired: wait for the child's phone to confirm the emoji.
    LaunchedEffect(step, emojiPollRetry) {
        if (step != ParentStep.EMOJI) return@LaunchedEffect
        if (!accountStatus.signedIn) {
            step = ParentStep.GOOGLE
            return@LaunchedEffect
        }
        val p = session ?: return@LaunchedEffect
        emojiPollError = false
        // 4.0.8: exponential backoff on network errors (2 s → 4 s → 8 s → … → max 30 s); after
        // 10 consecutive failures show an honest error with a retry button instead of polling
        // silently forever.
        var consecutiveFailures = 0
        var backoffMs = 2_000L
        while (true) {
            delay(backoffMs)
            val r = withContext(Dispatchers.IO) { runCatching { p.finish() } }
            val err = r.exceptionOrNull()
            if (err is RelayException && (err.status == 404 || err.status == 410)) { fail(err); return@LaunchedEffect }
            if (err != null) {
                consecutiveFailures++
                if (consecutiveFailures >= 10) {
                    emojiPollError = true
                    return@LaunchedEffect
                }
                backoffMs = (backoffMs * 2).coerceAtMost(30_000L)
                continue
            }
            consecutiveFailures = 0
            backoffMs = 2_000L
            // Normal "child has not confirmed yet" poll: keep polling every 2 s without backing off.
            val secrets: FamilySecrets = r.getOrNull() ?: continue
            // Once finish() returns a family, every local/wire finalization step must complete even
            // when addChild() flips FamilySync.paired and AppRoot removes this composable. Changing
            // step first (or using a cancellable IO block here) used to cancel PinSync/limits midway.
            runPairingFinalization {
                val typed = provenPin.orEmpty()
                provenPin = null
                FamilyStore.update { it.copy(role = DeviceRole.PARENT) }
                withContext(Dispatchers.IO) {
                    // This phone takes the family PIN it just proved (unless it already holds it).
                    runCatching {
                        val vault = com.childsafety.engine.security.ParentalSecurityManager(context.applicationContext)
                        if (typed.isNotEmpty() && !vault.matchesQuietly(typed)) vault.setPin(typed)
                    }
                }
                // 2.18.0: the first child exactly as before; another one gets its own slot and is selected.
                com.childsafety.engine.sync.ParentHousehold.addChild(context, secrets)
                com.childsafety.engine.sync.ParentSyncService.startIfNeeded(context)
                // The child's name goes across; the PIN record keeps both phones in step later.
                withContext(Dispatchers.IO) { com.childsafety.engine.sync.PinSync.send(context, newest = false) }
                com.childsafety.engine.sync.FamilyActions.updateLimits(FamilyStore.state.value.limits)
                // Publish PROFILE/DONE only after PIN and limits synchronization has finished.
                step = if (ParentProfile.state.value.completed) ParentStep.DONE else ParentStep.PROFILE
            }
            return@LaunchedEffect
        }
    }
    val haptics = com.childsafety.engine.ui.rememberHaptics()
    LaunchedEffect(step) {
        when (step) {
            ParentStep.EMOJI -> haptics.tick()
            ParentStep.PROFILE, ParentStep.DONE -> haptics.success()
            else -> Unit
        }
    }
    LaunchedEffect(failed) { if (failed) haptics.reject() }
    fun accept(text: String): Boolean {
        if (!accountStatus.signedIn) {
            step = ParentStep.GOOGLE
            return false
        }
        val invite = PairingInvite.parse(text.trim()) ?: return false
        if (scanned == null && step == ParentStep.SCAN && invite.sid !in rejected) scanned = invite
        return true
    }

    fun submitPin(value: String) {
        if (!accountStatus.signedIn) {
            step = ParentStep.GOOGLE
            return
        }
        val invite = scanned ?: return
        val p = session ?: return
        step = ParentStep.CLAIMING
        scope.launch {
            // Already in a family: the typed PIN must be the family PIN this phone holds. Saying so
            // here costs no attempt on the relay.
            val alreadyFamily = FamilySync.family != null
            val localOk = !alreadyFamily || withContext(Dispatchers.IO) {
                runCatching { com.childsafety.engine.security.ParentalSecurityManager(context.applicationContext).matchesQuietly(value) }.getOrDefault(true)
            }
            if (!localOk) {
                pinMessage = notFamilyPin; pinErrors++; pin = ""; step = ParentStep.PIN
                return@launch
            }
            val r = withContext(Dispatchers.IO) { runCatching { p.claim(invite, value) } }
            r.onSuccess { emoji = it; provenPin = value; pin = ""; pinMessage = null; step = ParentStep.EMOJI }
            r.onFailure { e ->
                if (e is RelayException && e.code == "wrong_pin" && e.attemptsLeft > 0) {
                    pinMessage = String.format(wrongLeftFormat, e.attemptsLeft) + if (alreadyFamily) "\n" + childDiffers else ""
                    attemptsLeft = e.attemptsLeft
                    pinErrors++; pin = ""; step = ParentStep.PIN
                } else {
                    fail(e)
                }
            }
        }
    }

    if (step == ParentStep.PROFILE) {
        ParentProfileOnboarding(onComplete = onClose)
        return
    }
    if (step == ParentStep.GOOGLE) {
        ScreenBackground {
            Column(Modifier.fillMaxSize().statusBarsPadding()) {
                if (closable) CloseRow(onClose)
                ParentGoogleSignInCard(
                    onSignedIn = { step = ParentStep.SCAN }, modifier = Modifier.weight(1f), statusBar = false,
                    extra = if (failed) ({ Notice(failureMessage(failure)) }) else null
                )
            }
        }
        return
    }

    val pinStep = step == ParentStep.PIN || step == ParentStep.CLAIMING
    PairingFrame(
        title = stringResource(
            when {
                pinStep -> R.string.pairing_pin_parent_title
                step == ParentStep.EMOJI -> R.string.pairing_compare_parent
                else -> R.string.pairing_title
            }
        ),
        body = when {
            pinStep -> stringResource(R.string.pairing_pin_parent_body)
            step == ParentStep.EMOJI -> if (emojiPollError) null else stringResource(R.string.pairing_parent_wait)
            step == ParentStep.SCAN -> stringResource(R.string.pairing_scan_body)
            else -> null
        },
        index = when { pinStep -> 2; step == ParentStep.SCAN -> 1; else -> 3 }, count = 3,
        onClose = onClose, closable = closable,
        bottom = when {
            pinStep -> ({
                SecondaryButton(stringResource(R.string.action_cancel), onClick = { fail(null) }, color = Sf.colors.secondary)
            })
            step == ParentStep.EMOJI && emojiPollError -> ({
                PrimaryButton(stringResource(R.string.action_retry), onClick = { emojiPollRetry++ })
            })
            step == ParentStep.SCAN -> ({
                CapsuleButton(stringResource(R.string.pairing_paste_link), onClick = {
                    val clip = context.getSystemService(android.content.ClipboardManager::class.java)?.primaryClip
                    val text = clip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()
                    pasteHint = !accept(text)
                }, modifier = Modifier.fillMaxWidth(), icon = Icons.Outlined.Link)
            })
            else -> null
        }
    ) {
        when (step) {
            ParentStep.GOOGLE, ParentStep.PROFILE -> Unit // handled above, outside the pairing frame
            ParentStep.DONE -> Done(onClose)
            ParentStep.EMOJI -> {
                EmojiCode(emoji.orEmpty())
                Spacer(Modifier.height(24.dp))
                if (emojiPollError) Notice(stringResource(R.string.pairing_emoji_connect_error))
                else SettlingDots(Modifier.align(Alignment.CenterHorizontally))
            }
            ParentStep.PIN, ParentStep.CLAIMING -> PinPad(
                title = null,
                entered = pin,
                message = pinMessage ?: when {
                    step == ParentStep.CLAIMING -> stringResource(R.string.pairing_pin_checking)
                    attemptsLeft in 1..4 -> stringResource(R.string.pairing_pin_attempts, attemptsLeft)
                    else -> null
                },
                messageIsError = pinMessage != null,
                errorCount = pinErrors,
                enabled = step == ParentStep.PIN,
                onChange = { value ->
                    pin = value
                    if (value.length == PIN_LENGTH) submitPin(value)
                }
            )
            ParentStep.SCAN -> {
                // Why the last code failed comes first: it says what to do before the next scan.
                if (failed) {
                    Notice(failureMessage(failure))
                    Spacer(Modifier.height(14.dp))
                }
                if (hasCamera) {
                    QrScanner(Modifier.fillMaxWidth().height(340.dp).clip(RoundedCornerShape(32.dp))) { text -> accept(text) }
                } else {
                    // 2.16: without the camera the scanner's place stays a quiet viewfinder (decoration
                    // only) instead of an empty page; pasting the link below still works.
                    ScanPlaceholder(Modifier.fillMaxWidth().height(260.dp))
                    // 4.0.8: after a denial (especially "don't ask again") offer the way back through
                    // the system settings, like the iOS parent's "Beállítások megnyitása".
                    if (cameraAsked) {
                        Spacer(Modifier.height(14.dp))
                        Body(stringResource(R.string.pairing_camera_denied_hint), small = true)
                        Spacer(Modifier.height(14.dp))
                        CapsuleButton(stringResource(R.string.pairing_camera_settings), onClick = {
                            val intent = Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                android.net.Uri.fromParts("package", context.packageName, null))
                            runCatching { context.startActivity(intent) }
                        }, modifier = Modifier.fillMaxWidth(), icon = SfIcons.Gear)
                    }
                }
                if (pasteHint) {
                    Spacer(Modifier.height(14.dp))
                    Body(stringResource(R.string.pairing_paste_hint), small = true)
                }
                if (scanned != null) {
                    Spacer(Modifier.height(18.dp))
                    SettlingDots(Modifier.align(Alignment.CenterHorizontally))
                }
            }
        }
    }
}

private enum class Step { QR, COMPARE, DONE }

/** A still viewfinder: four sand corner brackets around a QR glyph, on a dark card. Decoration only. */
@Composable
private fun ScanPlaceholder(modifier: Modifier = Modifier) {
    val shape = RoundedCornerShape(32.dp)
    Box(
        modifier.clip(shape).surface(shape).entrance(),
        contentAlignment = Alignment.Center
    ) {
        androidx.compose.foundation.Canvas(Modifier.size(170.dp)) {
            val len = size.minDimension * 0.24f
            val w = 3.dp.toPx()
            val c = SfPalette.Sand.copy(alpha = 0.85f)
            val r = size.width
            val b = size.height
            // top left, top right, bottom left, bottom right
            drawLine(c, androidx.compose.ui.geometry.Offset(0f, 0f), androidx.compose.ui.geometry.Offset(len, 0f), w, androidx.compose.ui.graphics.StrokeCap.Round)
            drawLine(c, androidx.compose.ui.geometry.Offset(0f, 0f), androidx.compose.ui.geometry.Offset(0f, len), w, androidx.compose.ui.graphics.StrokeCap.Round)
            drawLine(c, androidx.compose.ui.geometry.Offset(r, 0f), androidx.compose.ui.geometry.Offset(r - len, 0f), w, androidx.compose.ui.graphics.StrokeCap.Round)
            drawLine(c, androidx.compose.ui.geometry.Offset(r, 0f), androidx.compose.ui.geometry.Offset(r, len), w, androidx.compose.ui.graphics.StrokeCap.Round)
            drawLine(c, androidx.compose.ui.geometry.Offset(0f, b), androidx.compose.ui.geometry.Offset(len, b), w, androidx.compose.ui.graphics.StrokeCap.Round)
            drawLine(c, androidx.compose.ui.geometry.Offset(0f, b), androidx.compose.ui.geometry.Offset(0f, b - len), w, androidx.compose.ui.graphics.StrokeCap.Round)
            drawLine(c, androidx.compose.ui.geometry.Offset(r, b), androidx.compose.ui.geometry.Offset(r - len, b), w, androidx.compose.ui.graphics.StrokeCap.Round)
            drawLine(c, androidx.compose.ui.geometry.Offset(r, b), androidx.compose.ui.geometry.Offset(r, b - len), w, androidx.compose.ui.graphics.StrokeCap.Round)
        }
        androidx.compose.material3.Icon(
            androidx.compose.material.icons.Icons.Outlined.QrCode2,
            contentDescription = null,
            tint = SfPalette.Ink2,
            modifier = Modifier.size(64.dp)
        )
    }
}

/** Every pairing step in the setup's own frame: where it is, one headline, one sentence, the step. */
@Composable
private fun PairingFrame(
    title: String,
    body: String?,
    index: Int,
    count: Int,
    onClose: () -> Unit,
    closable: Boolean,
    bottom: (@Composable ColumnScope.() -> Unit)?,
    content: @Composable ColumnScope.() -> Unit
) {
    ScreenBackground {
        Column(Modifier.fillMaxSize()) {
            SetupProgress(index, count, onBack = null)
            if (closable) CloseRow(onClose)
            SetupPage(title = title, body = body, modifier = Modifier.weight(1f), statusBar = false, bottom = bottom, content = content)
        }
    }
}

@Composable
private fun CloseRow(onClose: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = Sf.gutter, vertical = 6.dp), horizontalArrangement = Arrangement.End) {
        CapsuleButton(stringResource(R.string.close), onClick = onClose, height = 40.dp)
    }
}

/** What went wrong and what to do about it, read out when it appears. */
@Composable
private fun Notice(text: String) {
    Row(
        Modifier.fillMaxWidth().surface(Sf.tileShape).padding(16.dp).semantics { liveRegion = LiveRegionMode.Polite },
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(Icons.Outlined.ErrorOutline, contentDescription = null, tint = Sf.colors.attention, modifier = Modifier.size(22.dp))
        Spacer(Modifier.width(14.dp))
        Text(text, style = MaterialTheme.typography.bodyLarge, color = Sf.colors.ink)
    }
}

@Composable
private fun Title(text: String) = Text(
    text, style = MaterialTheme.typography.headlineSmall, color = Sf.colors.ink, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth()
)

@Composable
private fun Body(text: String, small: Boolean = false, color: Color = Sf.text75) = Text(
    text, color = color, modifier = Modifier.fillMaxWidth(),
    style = if (small) MaterialTheme.typography.bodyMedium else MaterialTheme.typography.bodyLarge
)

@Composable
private fun EmojiCode(emoji: List<String>) {
    val label = emoji.joinToString(" ")
    Row(
        Modifier.fillMaxWidth().semantics { contentDescription = label },
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // 2.16: the four symbols pop in one after another (a spring, once), on sand tiles.
        val reduce = rememberReduceMotion()
        emoji.forEachIndexed { i, symbol ->
            val pop = remember(symbol) { androidx.compose.animation.core.Animatable(if (reduce) 1f else 0f) }
            androidx.compose.runtime.LaunchedEffect(symbol) {
                if (!reduce) {
                    kotlinx.coroutines.delay(180L + i * 110L)
                    pop.animateTo(1f, androidx.compose.animation.core.spring(dampingRatio = 0.5f, stiffness = 420f))
                }
            }
            Box(
                Modifier.weight(1f).aspectRatio(1f)
                    .graphicsLayer { scaleX = 0.4f + 0.6f * pop.value; scaleY = scaleX; alpha = pop.value.coerceIn(0f, 1f) }
                    .paper(RoundedCornerShape(24.dp)),
                contentAlignment = Alignment.Center
            ) {
                Text(symbol, fontSize = 42.sp)
            }
        }
    }
}

@Composable
private fun Done(onClose: () -> Unit) {
    // 2.16: the success moment: a ring draws itself, the check writes in, sand bursts out (once).
    val haptics = com.childsafety.engine.ui.rememberHaptics()
    androidx.compose.runtime.LaunchedEffect(Unit) { haptics.success() }
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        SuccessMark(120.dp)
    }
    Title(stringResource(R.string.pairing_done))
    PrimaryButton(stringResource(R.string.done), onClick = onClose)
}

/**
 * The pairing link as a QR code, one bitmap pixel per module (scaled up on screen without
 * filtering, so every module stays square). 3.7.7: level M instead of H: the ~123-character link
 * was a dense version-11 code (61 modules) under a logo and failed when slightly out of focus;
 * at M it is 41 modules with nothing covering it.
 */
internal fun qrBitmap(text: String): Bitmap {
    val matrix = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 0, 0, mapOf(
        EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M, EncodeHintType.MARGIN to 0
    ))
    val w = matrix.width
    val h = matrix.height
    val pixels = IntArray(w * h) { i -> if (matrix[i % w, i / w]) android.graphics.Color.BLACK else android.graphics.Color.WHITE }
    return Bitmap.createBitmap(pixels, w, h, Bitmap.Config.ARGB_8888)
}

/**
 * CameraX preview + ML Kit QR detection.
 *
 * 3.7.11: Uses [PreviewView.ImplementationMode.COMPATIBLE] (`TextureView`) instead of the default
 * `PERFORMANCE` (`SurfaceView`). When adding a second child from the parent tabs (`TodayScreen` or
 * `SettingsScreen`), this composable sits inside `TabbedApp`'s `.edgeFade(...)` offscreen
 * compositing layer (`CompositingStrategy.Offscreen`) and `AnimatedContent`. A `SurfaceView` cannot
 * punch through an offscreen hardware layer, leaving the camera active (analyzing QR codes) while
 * the visual preview stayed invisible behind the opaque background. `TextureView` composites
 * directly into the Compose layer and respects rounded clipping everywhere.
 */
@Composable
internal fun QrScanner(modifier: Modifier, onCode: (String) -> Unit) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current
    val executor = remember { Executors.newSingleThreadExecutor() }
    val scanner = remember {
        BarcodeScanning.getClient(
            com.google.mlkit.vision.barcode.BarcodeScannerOptions.Builder()
                .setBarcodeFormats(Barcode.FORMAT_QR_CODE)
                .build()
        )
    }
    val bound = remember { arrayOfNulls<ProcessCameraProvider>(1) }
    val latestOnCode by androidx.compose.runtime.rememberUpdatedState(onCode)
    // The scanner leaves the screen as soon as a code is accepted. The camera is bound to the
    // activity's lifecycle, so it must be unbound here first: shutting the analysis executor down
    // while the camera still delivered frames threw RejectedExecutionException (the crash after
    // scanning the child's QR code).
    DisposableEffect(lifecycle) {
        onDispose {
            runCatching { bound[0]?.unbindAll() }
            runCatching { scanner.close() }
            executor.shutdown()
        }
    }
    Box(
        modifier
            .background(Color.Black)
            .border(1.dp, SfPalette.Sand.copy(alpha = 0.25f), RoundedCornerShape(32.dp)),
        contentAlignment = Alignment.Center
    ) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { ctx ->
                val view = PreviewView(ctx).apply {
                    implementationMode = PreviewView.ImplementationMode.COMPATIBLE
                    scaleType = PreviewView.ScaleType.FILL_CENTER
                    layoutParams = android.view.ViewGroup.LayoutParams(
                        android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                        android.view.ViewGroup.LayoutParams.MATCH_PARENT
                    )
                }
                val providerFuture = ProcessCameraProvider.getInstance(ctx)
                providerFuture.addListener({
                    if (executor.isShutdown) return@addListener // already left the screen
                    val provider = runCatching { providerFuture.get() }.getOrNull() ?: return@addListener
                    bound[0] = provider
                    val preview = Preview.Builder().build().also { it.setSurfaceProvider(view.surfaceProvider) }
                    val analysis = ImageAnalysis.Builder()
                        .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                        .build()
                    analysis.setAnalyzer(executor) { proxy ->
                        val media = proxy.image
                        if (media == null) {
                            proxy.close()
                            return@setAnalyzer
                        }
                        scanner.process(InputImage.fromMediaImage(media, proxy.imageInfo.rotationDegrees))
                            .addOnSuccessListener { codes ->
                                codes.firstNotNullOfOrNull { it.rawValue }?.let { latestOnCode(it) }
                            }
                            .addOnCompleteListener { proxy.close() }
                    }
                    runCatching {
                        provider.unbindAll()
                        provider.bindToLifecycle(lifecycle, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis)
                    }
                }, ContextCompat.getMainExecutor(context))
                view
            }
        )
    }
}
