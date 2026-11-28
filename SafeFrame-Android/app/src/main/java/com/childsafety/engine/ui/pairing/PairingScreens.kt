package com.childsafety.engine.ui.pairing

import com.childsafety.engine.ui.theme.SfPalette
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
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import com.childsafety.engine.R
import com.childsafety.engine.core.sync.ChildPairing
import com.childsafety.engine.core.sync.FamilySecrets
import com.childsafety.engine.core.sync.PairingInvite
import com.childsafety.engine.core.sync.ParentPairing
import com.childsafety.engine.core.sync.RelayException
import com.childsafety.engine.family.DeviceRole
import com.childsafety.engine.family.FamilyStore
import com.childsafety.engine.sync.FamilySync
import com.childsafety.engine.ui.AppActions
import com.childsafety.engine.ui.PinCheck
import com.childsafety.engine.ui.components.CapsuleButton
import com.childsafety.engine.ui.components.SurfaceCard
import com.childsafety.engine.ui.components.PinPad
import com.childsafety.engine.ui.components.PrimaryButton
import com.childsafety.engine.ui.theme.ScreenBackground
import com.childsafety.engine.ui.theme.Sf
import com.childsafety.engine.ui.theme.SfIcons
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.common.InputImage
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.Executors

/** A pairing link opened from a message, waiting for the parent's pairing screen. */
object PendingInvite {
    val flow = kotlinx.coroutines.flow.MutableStateFlow<PairingInvite?>(null)
    var value: PairingInvite?
        get() = flow.value
        set(v) { flow.value = v }
}

/** Why a pairing step failed, in words a parent can act on (same cases as the iOS app). */
@Composable
private fun failureMessage(e: Throwable?): String = stringResource(
    when {
        e is RelayException && e.code == "rate_limited" -> R.string.pairing_err_rate
        e is RelayException && e.code == "already_claimed" -> R.string.pairing_err_claimed
        e is RelayException && e.code == "self_pairing" -> R.string.pairing_err_self
        e is RelayException && (e.status == 404 || e.status == 410 || e.code == "wrong_code" || e.code.startsWith("pairing_")) -> R.string.pairing_err_expired
        e is RelayException -> R.string.pairing_parent_failed
        e?.message?.contains("mismatch") == true -> R.string.pairing_qr_mismatch
        else -> R.string.pairing_failed
    }
)

/** Child's phone (Figma iOS 8:219): QR + code → four emoji → parent PIN → connected. */
@Composable
fun ChildPairingScreen(actions: AppActions, onClose: () -> Unit, closable: Boolean = true) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var attempt by remember { mutableIntStateOf(0) }
    var invite by remember { mutableStateOf<PairingInvite?>(null) }
    var emoji by remember { mutableStateOf<List<String>?>(null) }
    var step by remember { mutableStateOf(Step.QR) }
    var pin by remember { mutableStateOf("") }
    var failure by remember { mutableStateOf<Throwable?>(null) }
    var failed by remember { mutableStateOf(false) }
    var pinError by remember { mutableStateOf<String?>(null) }
    // Wrong PINs, for the pad's shake: a second wrong PIN leaves pinError unchanged.
    var wrongPins by remember { mutableIntStateOf(0) }
    val session = remember(attempt) { FamilySync.api?.let { ChildPairing(it, FamilySync.identity, FamilySync.family) } }
    val wrongPin = stringResource(R.string.pin_wrong)
    val confirmFailed = stringResource(R.string.pairing_failed)
    fun restart() { invite = null; emoji = null; failure = null; failed = false; pinError = null; step = Step.QR; attempt++ }
    val haptics = com.childsafety.engine.ui.rememberHaptics()
    LaunchedEffect(step) {
        when (step) {
            Step.COMPARE -> haptics.tick()
            Step.DONE -> haptics.success()
            else -> Unit
        }
    }
    LaunchedEffect(failed) { if (failed) haptics.reject() }

    LaunchedEffect(attempt) {
        val s = session ?: run { failed = true; return@LaunchedEffect }
        runCatching { withContext(Dispatchers.IO) { FamilySync.register(); s.start() } }
            .onSuccess { invite = it }
            .onFailure { failure = it; failed = true; return@LaunchedEffect }
        var misses = 0
        while (step == Step.QR) {
            delay(2000)
            val r = withContext(Dispatchers.IO) { runCatching { s.poll() } }
            r.onSuccess { e -> misses = 0; if (e != null) { emoji = e; step = Step.COMPARE } }
            r.onFailure {
                // An expired code never comes back; a flaky network gets a few more tries.
                val gone = it is RelayException && (it.status == 404 || it.status == 410)
                if (gone || ++misses >= 5) { failure = it; failed = true; return@LaunchedEffect }
            }
        }
    }

    PairingFrame(onClose, closable) {
        when (step) {
            Step.QR -> {
                Body(stringResource(R.string.pairing_child_body))
                SurfaceCard(padding = androidx.compose.foundation.layout.PaddingValues(24.dp)) {
                    val qr = remember(invite) { invite?.let { qrBitmap(it.toUri()) } }
                    Box(Modifier.align(Alignment.CenterHorizontally).size(220.dp), contentAlignment = Alignment.Center) {
                        if (qr != null) {
                            Image(
                                qr.asImageBitmap(), contentDescription = stringResource(R.string.pairing_qr_a11y),
                                filterQuality = FilterQuality.None,
                                modifier = Modifier.fillMaxSize().clip(RoundedCornerShape(22.dp)).background(Color.White).padding(14.dp)
                            )
                            Box(Modifier.size(40.dp).clip(RoundedCornerShape(10.dp)).background(SfPalette.Page), contentAlignment = Alignment.Center) {
                                androidx.compose.material3.Icon(SfIcons.Id, null, tint = SfPalette.Primary, modifier = Modifier.size(20.dp))
                            }
                        } else if (!failed) {
                            CircularProgressIndicator(color = SfPalette.Primary)
                        }
                    }
                    invite?.let {
                        Spacer(Modifier.height(14.dp))
                        Text(
                            stringResource(R.string.pairing_code, it.code.take(3) + "-" + it.code.takeLast(3)),
                            style = MaterialTheme.typography.titleMedium, color = Sf.colors.ink,
                            modifier = Modifier.align(Alignment.CenterHorizontally)
                        )
                    }
                }
                invite?.takeIf { !failed }?.let { inv ->
                    // Without a camera: send the link to the parent phone (any messenger) and paste it there.
                    CapsuleButton(stringResource(R.string.pairing_send_link), onClick = {
                        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, inv.toUri())
                        runCatching { context.startActivity(Intent.createChooser(send, null)) }
                    }, modifier = Modifier.fillMaxWidth(), icon = SfIcons.Send)
                }
                Body(stringResource(R.string.pairing_code_rules), small = true)
            }
            Step.COMPARE -> {
                Title(stringResource(R.string.pairing_compare_child))
                EmojiCode(emoji.orEmpty())
                Body(stringResource(R.string.pairing_compare_body))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    CapsuleButton(stringResource(R.string.pairing_no_match), onClick = { restart() }, modifier = Modifier.weight(1f))
                    CapsuleButton(stringResource(R.string.pairing_match), onClick = { step = Step.PIN }, modifier = Modifier.weight(1f), filled = true, icon = SfIcons.Check)
                }
            }
            Step.PIN -> PinPad(
                title = stringResource(R.string.pairing_pin_title),
                entered = pin,
                message = pinError,
                messageIsError = pinError != null,
                errorCount = wrongPins,
                onChange = { value ->
                    pin = value
                    if (value.length == 4) {
                        pin = ""
                        scope.launch {
                            if (actions.checkPin(value) != PinCheck.Ok) { pinError = wrongPin; wrongPins++; return@launch }
                            val secrets = withContext(Dispatchers.IO) { runCatching { session?.confirm() }.getOrNull() }
                            if (secrets == null) { pinError = confirmFailed; return@launch }
                            step = Step.DONE
                            FamilySync.savePairing(secrets)
                            com.childsafety.engine.location.LocationReporter.start(context)
                            // The parent's phone takes over this phone's parent PIN.
                            // Shares this phone's PIN only if the parent's phone has none yet: the parent's PIN wins.
                            withContext(Dispatchers.IO) { com.childsafety.engine.sync.PinSync.send(context, newest = false) }
                        }
                    }
                }
            )
            Step.DONE -> Done(onClose)
        }
        if (failed && step == Step.QR) {
            Body(if (session == null) stringResource(R.string.pairing_no_server) else failureMessage(failure), color = Sf.colors.attention)
            PrimaryButton(stringResource(R.string.pairing_new_code), onClick = { restart() })
        }
    }
}

/** Parent phone: scan the QR (or paste the link), show the emoji, wait until the child's phone confirms. */
@Composable
fun ParentPairingScreen(onClose: () -> Unit, closable: Boolean = true) {
    val context = LocalContext.current
    var hasCamera by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
    }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { hasCamera = it }
    var emoji by remember { mutableStateOf<List<String>?>(null) }
    var done by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf<Throwable?>(null) }
    var failed by remember { mutableStateOf(false) }
    var scanned by remember { mutableStateOf<PairingInvite?>(null) }
    // The scanner reports the same code many times a second: one claim per code, and a failed
    // code is not tried again (that flood used to hit the relay's rate limit).
    var rejected by remember { mutableStateOf(setOf<String>()) }
    var pasteHint by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) { if (!hasCamera) launcher.launch(Manifest.permission.CAMERA) }
    // A tapped pairing link counts like a scanned QR code.
    val linked by PendingInvite.flow.collectAsState()
    LaunchedEffect(linked) {
        linked?.let { PendingInvite.value = null; if (scanned == null && emoji == null && it.sid !in rejected) scanned = it }
    }
    LaunchedEffect(scanned) {
        val invite = scanned ?: return@LaunchedEffect
        val api = FamilySync.api ?: return@LaunchedEffect
        failed = false
        val session = ParentPairing(api, FamilySync.identity, FamilySync.family)
        val result = withContext(Dispatchers.IO) {
            runCatching { FamilySync.register(); session.claim(invite) }
        }
        result.onFailure {
            failure = it; failed = true
            rejected = rejected + invite.sid
            scanned = null
            return@LaunchedEffect
        }
        emoji = result.getOrNull()
        while (true) {
            delay(2000)
            val secrets: FamilySecrets? = withContext(Dispatchers.IO) { runCatching { session.finish() }.getOrNull() }
            if (secrets != null) {
                FamilyStore.update { it.copy(role = DeviceRole.PARENT) }
                done = true
                FamilySync.savePairing(secrets)
                // Everything is set on the parent's phone: its PIN and the child's name go across.
                withContext(Dispatchers.IO) { com.childsafety.engine.sync.PinSync.send(context, newest = true) }
                com.childsafety.engine.sync.FamilyActions.updateLimits(FamilyStore.state.value.limits)
                return@LaunchedEffect
            }
        }
    }
    val haptics = com.childsafety.engine.ui.rememberHaptics()
    LaunchedEffect(emoji != null) { if (emoji != null) haptics.tick() }
    LaunchedEffect(done) { if (done) haptics.success() }
    LaunchedEffect(failed) { if (failed) haptics.reject() }
    fun accept(text: String): Boolean {
        val invite = PairingInvite.parse(text.trim()) ?: return false
        if (scanned == null && emoji == null && invite.sid !in rejected) scanned = invite
        return true
    }

    PairingFrame(onClose, closable) {
        when {
            done -> Done(onClose)
            emoji != null -> {
                Title(stringResource(R.string.pairing_compare_parent))
                EmojiCode(emoji.orEmpty())
                Body(stringResource(R.string.pairing_parent_wait))
                CircularProgressIndicator(color = SfPalette.Primary, modifier = Modifier.align(Alignment.CenterHorizontally))
            }
            else -> {
                Body(stringResource(R.string.pairing_scan_body))
                if (hasCamera) {
                    QrScanner(Modifier.fillMaxWidth().height(320.dp).clip(RoundedCornerShape(32.dp))) { text -> accept(text) }
                }
                CapsuleButton(stringResource(R.string.pairing_paste_link), onClick = {
                    val clip = context.getSystemService(android.content.ClipboardManager::class.java)?.primaryClip
                    val text = clip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()
                    pasteHint = !accept(text)
                }, modifier = Modifier.fillMaxWidth())
                if (pasteHint) Body(stringResource(R.string.pairing_paste_hint), small = true)
                if (scanned != null) CircularProgressIndicator(color = SfPalette.Primary, modifier = Modifier.align(Alignment.CenterHorizontally))
            }
        }
        if (failed) Body(failureMessage(failure), color = Sf.colors.attention)
    }
}

private enum class Step { QR, COMPARE, PIN, DONE }

@Composable
private fun PairingFrame(onClose: () -> Unit, closable: Boolean, content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit) {
    ScreenBackground {
        Column(
            Modifier.fillMaxSize().statusBarsPadding().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp)
        ) {
            if (closable) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    CapsuleButton(stringResource(R.string.close), onClick = onClose, height = 40.dp)
                }
            } else {
                Spacer(Modifier.height(24.dp))
            }
            Text(
                stringResource(R.string.pairing_title), color = Sf.colors.ink, textAlign = TextAlign.Center,
                style = MaterialTheme.typography.displaySmall.copy(fontSize = 30.sp, lineHeight = 36.sp),
                modifier = Modifier.fillMaxWidth()
            )
            content()
        }
    }
}

@Composable
private fun Title(text: String) = Text(
    text, style = MaterialTheme.typography.headlineSmall, color = Sf.colors.ink, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth()
)

@Composable
private fun Body(text: String, small: Boolean = false, color: Color = Sf.text75) = Text(
    text, color = color, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth(),
    style = if (small) MaterialTheme.typography.bodySmall else MaterialTheme.typography.bodyLarge.copy(fontSize = 16.sp)
)

@Composable
private fun EmojiCode(emoji: List<String>) {
    val label = emoji.joinToString(" ")
    Row(
        Modifier.fillMaxWidth().semantics { contentDescription = label },
        horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally)
    ) {
        emoji.forEach {
            Box(Modifier.size(64.dp).clip(RoundedCornerShape(18.dp)).background(SfPalette.Raised), contentAlignment = Alignment.Center) {
                Text(it, fontSize = 36.sp)
            }
        }
    }
}

@Composable
private fun Done(onClose: () -> Unit) {
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        Box(Modifier.size(96.dp).clip(RoundedCornerShape(48.dp)).background(SfPalette.Raised).border(1.dp, SfPalette.Hairline, RoundedCornerShape(48.dp)), contentAlignment = Alignment.Center) {
            androidx.compose.material3.Icon(SfIcons.Check, null, tint = SfPalette.Positive, modifier = Modifier.size(40.dp))
        }
    }
    Title(stringResource(R.string.pairing_done))
    PrimaryButton(stringResource(R.string.done), onClick = onClose)
}

private fun qrBitmap(text: String, size: Int = 600): Bitmap {
    val matrix = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size, mapOf(
        EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.H, EncodeHintType.MARGIN to 0
    ))
    val pixels = IntArray(size * size) { i -> if (matrix[i % size, i / size]) android.graphics.Color.BLACK else android.graphics.Color.WHITE }
    return Bitmap.createBitmap(pixels, size, size, Bitmap.Config.ARGB_8888)
}

/** CameraX preview + ML Kit QR detection. */
@Composable
private fun QrScanner(modifier: Modifier, onCode: (String) -> Unit) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current
    val executor = remember { Executors.newSingleThreadExecutor() }
    val bound = remember { arrayOfNulls<ProcessCameraProvider>(1) }
    val latestOnCode by androidx.compose.runtime.rememberUpdatedState(onCode)
    // The scanner leaves the screen as soon as a code is accepted. The camera is bound to the
    // activity's lifecycle, so it must be unbound here first: shutting the analysis executor down
    // while the camera still delivered frames threw RejectedExecutionException (the crash after
    // scanning the child's QR code).
    DisposableEffect(Unit) {
        onDispose {
            runCatching { bound[0]?.unbindAll() }
            executor.shutdown()
        }
    }
    AndroidView(modifier = modifier, factory = { ctx ->
        val view = PreviewView(ctx)
        val providerFuture = ProcessCameraProvider.getInstance(ctx)
        providerFuture.addListener({
            if (executor.isShutdown) return@addListener // already left the screen
            val provider = providerFuture.get()
            bound[0] = provider
            val preview = Preview.Builder().build().also { it.setSurfaceProvider(view.surfaceProvider) }
            val scanner = BarcodeScanning.getClient(
                com.google.mlkit.vision.barcode.BarcodeScannerOptions.Builder().setBarcodeFormats(Barcode.FORMAT_QR_CODE).build()
            )
            val analysis = ImageAnalysis.Builder().setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST).build()
            analysis.setAnalyzer(executor) { proxy ->
                val media = proxy.image
                if (media == null) { proxy.close(); return@setAnalyzer }
                scanner.process(InputImage.fromMediaImage(media, proxy.imageInfo.rotationDegrees))
                    .addOnSuccessListener { codes -> codes.firstNotNullOfOrNull { it.rawValue }?.let { latestOnCode(it) } }
                    .addOnCompleteListener { proxy.close() }
            }
            runCatching {
                provider.unbindAll()
                provider.bindToLifecycle(lifecycle, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis)
            }
        }, ContextCompat.getMainExecutor(context))
        view
    })
}
