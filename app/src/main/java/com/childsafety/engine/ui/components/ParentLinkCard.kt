package com.childsafety.engine.ui.components

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.view.inputmethod.InputMethodManager
import android.widget.Toast
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.childsafety.engine.BuildConfig
import com.childsafety.engine.capture.MediaProjectionService
import com.childsafety.engine.parent.AlertReporter
import com.childsafety.engine.parent.ApiResult
import com.childsafety.engine.parent.DeviceStatus
import com.childsafety.engine.parent.ParentAlerts
import com.childsafety.engine.parent.ParentApiClient
import com.childsafety.engine.parent.ParentLink
import com.childsafety.engine.parent.ParentLinkStore
import com.childsafety.engine.parent.ParentMonitoring
import com.childsafety.engine.ui.theme.Glassmorphism
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private data class SetupState(
    val keyboardEnabled: Boolean = false,
    val keyboardSelected: Boolean = false,
    val accessibility: Boolean = false,
    val protection: Boolean = false,
    val pending: Int = 0
)

private fun readSetup(context: Context) = SetupState(
    keyboardEnabled = DeviceStatus.isKeyboardEnabled(context),
    keyboardSelected = DeviceStatus.isKeyboardSelected(context),
    accessibility = DeviceStatus.isAccessibilityEnabled(context),
    protection = MediaProjectionService.isServiceRunning,
    pending = ParentAlerts.queue(context).size()
)

/**
 * Parent notifications: pairing with the parent server, setup checklist for the keyboard and
 * accessibility service, test alert and PIN-protected unpairing.
 */
@Composable
fun ParentLinkCard(
    verifyPin: (String) -> Boolean,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val store = remember { ParentLinkStore.get(context) }
    val link by store.link.collectAsState()
    var setup by remember { mutableStateOf(SetupState()) }
    var showUnpair by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        while (true) {
            setup = withContext(Dispatchers.IO) { readSetup(context) }
            delay(1500)
        }
    }

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = Glassmorphism.ObsidianSurface,
        border = androidx.compose.foundation.BorderStroke(1.dp, Color.White.copy(alpha = 0.06f))
    ) {
        Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Icon(Icons.Default.NotificationsActive, null, tint = Glassmorphism.ElectricCyan, modifier = Modifier.size(22.dp))
                Column {
                    Text("Szülői értesítések", fontWeight = FontWeight.SemiBold, fontSize = 16.sp, color = Color.White)
                    Text(
                        "Veszélyes kifejezésnél a szülő push értesítést és e-mailt kap képernyőképpel.",
                        fontSize = 12.sp, color = Color(0xFF94A3B8)
                    )
                }
            }

            val current = link
            if (current == null) {
                PairingForm(store)
            } else {
                PairedHeader(current)
                SetupChecklist(context, setup)
                if (setup.pending > 0) {
                    Text("Küldésre vár: ${setup.pending} riasztás (internetkapcsolatra vár)",
                        fontSize = 12.sp, color = Glassmorphism.AmberWarning)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedButton(
                        onClick = {
                            AlertReporter.reportTest(context)
                            Toast.makeText(context, "Teszt riasztás elküldve a szülőnek", Toast.LENGTH_SHORT).show()
                        },
                        enabled = !current.revoked,
                        modifier = Modifier.weight(1f)
                    ) { Text("Teszt riasztás", fontSize = 13.sp) }
                    OutlinedButton(onClick = { showUnpair = true }, modifier = Modifier.weight(1f)) {
                        Text("Leválasztás", fontSize = 13.sp, color = Glassmorphism.SunsetCoral)
                    }
                }
            }
        }
    }

    if (showUnpair) {
        UnpairDialog(
            requirePin = link?.revoked != true,
            verifyPin = verifyPin,
            onDone = { ok ->
                showUnpair = false
                if (ok) {
                    store.clear()
                    ParentMonitoring.onUnpaired(context)
                    Toast.makeText(context, "Eszköz leválasztva", Toast.LENGTH_SHORT).show()
                }
            }
        )
    }
}

@Composable
private fun PairingForm(store: ParentLinkStore) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var server by remember { mutableStateOf(store.lastServerUrl) }
    var code by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    Text(
        "A szülő a szülői felületen (Eszközök → Új eszköz párosítása) kér egy kódot. Írd be ide:",
        fontSize = 13.sp, color = Color(0xFFCBD5E1)
    )
    OutlinedTextField(
        value = server, onValueChange = { server = it; error = null },
        label = { Text("Szerver címe") }, singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
        modifier = Modifier.fillMaxWidth()
    )
    OutlinedTextField(
        value = code, onValueChange = { v -> code = v.filter { it.isDigit() || it == '-' }.take(9); error = null },
        label = { Text("Párosító kód (pl. 1234-5678)") }, singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        modifier = Modifier.fillMaxWidth()
    )
    error?.let { Text(it, color = Glassmorphism.SunsetCoral, fontSize = 12.sp) }
    Button(
        onClick = {
            val url = try { ParentApiClient.normalizeServerUrl(server) } catch (e: IllegalArgumentException) {
                error = e.message; return@Button
            }
            if (code.count { it.isDigit() } != 8) { error = "A kód 8 számjegyből áll"; return@Button }
            busy = true
            scope.launch {
                val deviceName = "${Build.MANUFACTURER.replaceFirstChar { it.uppercase() }} ${Build.MODEL}"
                val r = withContext(Dispatchers.IO) {
                    ParentApiClient().pair(url, code, deviceName, BuildConfig.VERSION_NAME)
                }
                busy = false
                when (r) {
                    is ApiResult.Ok -> {
                        store.save(ParentLink(url, r.value.deviceId, r.value.deviceToken, r.value.childName, revoked = false))
                        ParentMonitoring.onPaired(context)
                        Toast.makeText(context, "Párosítva: ${r.value.childName}", Toast.LENGTH_LONG).show()
                    }
                    is ApiResult.Rejected -> error = r.message
                    is ApiResult.Retry -> error = "A szerver nem érhető el (${r.message})"
                    ApiResult.Unauthorized -> error = "Elutasítva"
                }
            }
        },
        enabled = !busy,
        shape = RoundedCornerShape(10.dp),
        colors = ButtonDefaults.buttonColors(containerColor = Glassmorphism.ElectricBlue),
        modifier = Modifier.fillMaxWidth()
    ) {
        if (busy) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = Color.White)
        else Text("Párosítás", fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun PairedHeader(link: ParentLink) {
    if (link.revoked) {
        Text(
            "A szülő eltávolította ezt az eszközt. Válaszd le, majd párosítsd újra egy új kóddal.",
            color = Glassmorphism.SunsetCoral, fontSize = 13.sp
        )
    } else {
        Column {
            Text("Párosítva: ${link.childName}", color = Glassmorphism.CyberLime, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
            Text(link.serverUrl, color = Color(0xFF64748B), fontSize = 11.sp)
        }
    }
}

@Composable
private fun SetupChecklist(context: Context, s: SetupState) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        ChecklistRow("SafeFrame billentyűzet engedélyezve", s.keyboardEnabled, "Engedélyez") {
            context.startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
        ChecklistRow("SafeFrame billentyűzet kiválasztva", s.keyboardSelected, "Kiválaszt", enabled = s.keyboardEnabled) {
            context.getSystemService(InputMethodManager::class.java)?.showInputMethodPicker()
        }
        ChecklistRow("Képernyőkép + tartalék figyelés (akadálymentesítés)", s.accessibility, "Bekapcsol") {
            context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
        if (!s.accessibility && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Text(
                "Ha a kapcsoló szürke: Alkalmazásinfó → ⋮ menü → „Korlátozott beállítások engedélyezése”, majd próbáld újra.",
                fontSize = 11.sp, color = Color(0xFF94A3B8)
            )
            TextButton(onClick = {
                context.startActivity(
                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }) { Text("Alkalmazásinfó megnyitása", fontSize = 12.sp) }
        }
        ChecklistRow("Képernyővédelem fut (képernyőkép tartalék)", s.protection, null) {}
    }
}

@Composable
private fun ChecklistRow(label: String, ok: Boolean, action: String?, enabled: Boolean = true, onClick: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Icon(
            if (ok) Icons.Default.CheckCircle else Icons.Default.ErrorOutline, null,
            tint = if (ok) Glassmorphism.CyberLime else Glassmorphism.AmberWarning,
            modifier = Modifier.size(20.dp)
        )
        Text(label, fontSize = 13.sp, color = Color.White, modifier = Modifier.weight(1f))
        if (!ok && action != null) {
            TextButton(onClick = onClick, enabled = enabled, contentPadding = PaddingValues(horizontal = 8.dp)) {
                Text(action, fontSize = 12.sp)
            }
        }
    }
}

@Composable
private fun UnpairDialog(requirePin: Boolean, verifyPin: (String) -> Boolean, onDone: (Boolean) -> Unit) {
    var pin by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = { onDone(false) },
        title = { Text("Leválasztás a szülőről") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Leválasztás után a szülő nem kap több értesítést erről a telefonról.")
                if (requirePin) {
                    OutlinedTextField(
                        value = pin, onValueChange = { pin = it.filter(Char::isDigit).take(4); error = null },
                        label = { Text("Szülői PIN") }, singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword)
                    )
                    error?.let { Text(it, color = Glassmorphism.SunsetCoral, fontSize = 12.sp) }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                if (!requirePin || verifyPin(pin)) onDone(true) else error = "Hibás PIN (vagy zárolva)"
            }) { Text("Leválasztás", color = Glassmorphism.SunsetCoral) }
        },
        dismissButton = { TextButton(onClick = { onDone(false) }) { Text("Mégse") } }
    )
}
