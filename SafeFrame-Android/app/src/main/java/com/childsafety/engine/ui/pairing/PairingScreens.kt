package com.childsafety.engine.ui.pairing

import android.Manifest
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
import androidx.compose.runtime.getValue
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
import com.childsafety.engine.family.DeviceRole
import com.childsafety.engine.family.FamilyStore
import com.childsafety.engine.sync.FamilySync
import com.childsafety.engine.ui.AppActions
import com.childsafety.engine.ui.PinCheck
import com.childsafety.engine.ui.components.CapsuleButton
import com.childsafety.engine.ui.components.GlassCard
import com.childsafety.engine.ui.components.PinPad
import com.childsafety.engine.ui.components.PrimaryButton
import com.childsafety.engine.ui.theme.Aurora
import com.childsafety.engine.ui.theme.AuroraBackground
import com.childsafety.engine.ui.theme.Sf
import com.childsafety.engine.ui.theme.SfBrush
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

/** Child's phone (Figma iOS 8:219): QR + code → four emoji → parent PIN → connected. */
@Composable
fun ChildPairingScreen(actions: AppActions, onClose: () -> Unit) {
    val scope = rememberCoroutineScope()
    var invite by remember { mutableStateOf<PairingInvite?>(null) }
    var emoji by remember { mutableStateOf<List<String>?>(null) }
    var step by remember { mutableStateOf(Step.QR) }
    var pin by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    val session = remember { FamilySync.api?.let { ChildPairing(it, FamilySync.identity, FamilySync.family) } }
    val noServer = stringResource(R.string.pairing_no_server)
    val failed = stringResource(R.string.pairing_failed)
    val wrongPin = stringResource(R.string.pin_wrong)

    LaunchedEffect(session) {
        if (session == null) { error = noServer; return@LaunchedEffect }
        runCatching {
            withContext(Dispatchers.IO) { FamilySync.register(); session.start() }
        }.onSuccess { invite = it }.onFailure { error = failed; return@LaunchedEffect }
        while (step == Step.QR) {
            delay(2000)
            val e = withContext(Dispatchers.IO) { runCatching { session.poll() }.getOrNull() }
            if (e != null) { emoji = e; step = Step.COMPARE }
        }
    }

    PairingFrame(onClose) {
        when (step) {
            Step.QR -> {
                Body(stringResource(R.string.pairing_child_body))
                GlassCard(padding = androidx.compose.foundation.layout.PaddingValues(24.dp)) {
                    val qr = remember(invite) { invite?.let { qrBitmap(it.toUri()) } }
                    Box(Modifier.align(Alignment.CenterHorizontally).size(220.dp), contentAlignment = Alignment.Center) {
                        if (qr != null) {
                            Image(
                                qr.asImageBitmap(), contentDescription = stringResource(R.string.pairing_qr_a11y),
                                filterQuality = FilterQuality.None,
                                modifier = Modifier.fillMaxSize().clip(RoundedCornerShape(22.dp)).background(Color.White).padding(14.dp)
                            )
                            Box(Modifier.size(38.dp).clip(RoundedCornerShape(10.dp)).background(SfBrush.Primary), contentAlignment = Alignment.Center) {
                                androidx.compose.material3.Icon(SfIcons.Id, null, tint = Color.White, modifier = Modifier.size(20.dp))
                            }
                        } else {
                            CircularProgressIndicator(color = Color.White)
                        }
                    }
                    invite?.let {
                        Spacer(Modifier.height(14.dp))
                        Text(
                            stringResource(R.string.pairing_code, it.code.take(3) + "-" + it.code.takeLast(3)),
                            style = MaterialTheme.typography.titleMedium, color = Color.White,
                            modifier = Modifier.align(Alignment.CenterHorizontally)
                        )
                    }
                }
                Body(stringResource(R.string.pairing_code_rules), small = true)
            }
            Step.COMPARE -> {
                Title(stringResource(R.string.pairing_compare_child))
                EmojiCode(emoji.orEmpty())
                Body(stringResource(R.string.pairing_compare_body))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    CapsuleButton(stringResource(R.string.pairing_no_match), onClick = onClose, modifier = Modifier.weight(1f))
                    CapsuleButton(stringResource(R.string.pairing_match), onClick = { step = Step.PIN }, modifier = Modifier.weight(1f), filled = true, icon = SfIcons.Check)
                }
            }
            Step.PIN -> PinPad(
                title = stringResource(R.string.pairing_pin_title),
                entered = pin,
                message = error,
                messageIsError = error != null,
                onChange = { value ->
                    pin = value
                    if (value.length == 4) {
                        pin = ""
                        scope.launch {
                            if (actions.checkPin(value) != PinCheck.Ok) { error = wrongPin; return@launch }
                            val secrets = withContext(Dispatchers.IO) { runCatching { session?.confirm() }.getOrNull() }
                            if (secrets == null) { error = failed; return@launch }
                            FamilySync.savePairing(secrets)
                            step = Step.DONE
                        }
                    }
                }
            )
            Step.DONE -> Done(onClose)
        }
        error?.takeIf { step != Step.PIN }?.let { Body(it, color = Sf.colors.attention) }
    }
}

/** Parent phone: scan the QR, show the emoji, wait until the child's phone confirms. */
@Composable
fun ParentPairingScreen(onClose: () -> Unit) {
    val context = LocalContext.current
    var hasCamera by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
    }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { hasCamera = it }
    var emoji by remember { mutableStateOf<List<String>?>(null) }
    var done by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var scanned by remember { mutableStateOf<PairingInvite?>(null) }
    val failed = stringResource(R.string.pairing_parent_failed)
    val mismatch = stringResource(R.string.pairing_qr_mismatch)

    LaunchedEffect(Unit) { if (!hasCamera) launcher.launch(Manifest.permission.CAMERA) }
    LaunchedEffect(scanned) {
        val invite = scanned ?: return@LaunchedEffect
        val api = FamilySync.api ?: return@LaunchedEffect
        val session = ParentPairing(api, FamilySync.identity, FamilySync.family)
        val result = withContext(Dispatchers.IO) {
            runCatching { FamilySync.register(); session.claim(invite) }
        }
        result.onFailure { error = if (it.message?.contains("mismatch") == true) mismatch else failed; scanned = null; return@LaunchedEffect }
        emoji = result.getOrNull()
        while (true) {
            delay(2000)
            val secrets: FamilySecrets? = withContext(Dispatchers.IO) { runCatching { session.finish() }.getOrNull() }
            if (secrets != null) {
                FamilyStore.update { it.copy(role = DeviceRole.PARENT) }
                FamilySync.savePairing(secrets)
                done = true
                return@LaunchedEffect
            }
        }
    }

    PairingFrame(onClose) {
        when {
            done -> Done(onClose)
            emoji != null -> {
                Title(stringResource(R.string.pairing_compare_parent))
                EmojiCode(emoji.orEmpty())
                Body(stringResource(R.string.pairing_parent_wait))
                CircularProgressIndicator(color = Color.White, modifier = Modifier.align(Alignment.CenterHorizontally))
            }
            else -> {
                Body(stringResource(R.string.pairing_scan_body))
                if (hasCamera) {
                    QrScanner(Modifier.fillMaxWidth().height(320.dp).clip(RoundedCornerShape(32.dp))) { text ->
                        if (scanned == null) PairingInvite.parse(text)?.let { scanned = it }
                    }
                }
            }
        }
        error?.let { Body(it, color = Sf.colors.attention) }
    }
}

private enum class Step { QR, COMPARE, PIN, DONE }

@Composable
private fun PairingFrame(onClose: () -> Unit, content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit) {
    AuroraBackground(Aurora.Child) {
        Column(
            Modifier.fillMaxSize().statusBarsPadding().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp)
        ) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                CapsuleButton(stringResource(R.string.close), onClick = onClose, height = 40.dp)
            }
            Text(
                stringResource(R.string.pairing_title), color = Color.White, textAlign = TextAlign.Center,
                style = MaterialTheme.typography.displaySmall.copy(fontSize = 30.sp, lineHeight = 36.sp),
                modifier = Modifier.fillMaxWidth()
            )
            content()
        }
    }
}

@Composable
private fun Title(text: String) = Text(
    text, style = MaterialTheme.typography.headlineSmall, color = Color.White, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth()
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
            Box(Modifier.size(64.dp).clip(RoundedCornerShape(18.dp)).background(Color.White.copy(alpha = 0.14f)), contentAlignment = Alignment.Center) {
                Text(it, fontSize = 36.sp)
            }
        }
    }
}

@Composable
private fun Done(onClose: () -> Unit) {
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        Box(Modifier.size(120.dp).clip(RoundedCornerShape(60.dp)).background(SfBrush.Time), contentAlignment = Alignment.Center) {
            androidx.compose.material3.Icon(SfIcons.Check, null, tint = Color.White, modifier = Modifier.size(44.dp))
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
    DisposableEffect(Unit) { onDispose { executor.shutdown() } }
    AndroidView(modifier = modifier, factory = { ctx ->
        val view = PreviewView(ctx)
        val providerFuture = ProcessCameraProvider.getInstance(ctx)
        providerFuture.addListener({
            val provider = providerFuture.get()
            val preview = Preview.Builder().build().also { it.setSurfaceProvider(view.surfaceProvider) }
            val scanner = BarcodeScanning.getClient(
                com.google.mlkit.vision.barcode.BarcodeScannerOptions.Builder().setBarcodeFormats(Barcode.FORMAT_QR_CODE).build()
            )
            val analysis = ImageAnalysis.Builder().setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST).build()
            analysis.setAnalyzer(executor) { proxy ->
                val media = proxy.image
                if (media == null) { proxy.close(); return@setAnalyzer }
                scanner.process(InputImage.fromMediaImage(media, proxy.imageInfo.rotationDegrees))
                    .addOnSuccessListener { codes -> codes.firstNotNullOfOrNull { it.rawValue }?.let(onCode) }
                    .addOnCompleteListener { proxy.close() }
            }
            provider.unbindAll()
            provider.bindToLifecycle(lifecycle, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis)
        }, ContextCompat.getMainExecutor(context))
        view
    })
}
