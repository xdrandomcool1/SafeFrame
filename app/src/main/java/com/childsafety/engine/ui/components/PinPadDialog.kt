package com.childsafety.engine.ui.components

import androidx.compose.animation.*
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Backspace
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.childsafety.engine.ui.theme.Glassmorphism

enum class PinDialogMode {
    AUTHENTICATE_TO_STOP,
    SETUP_NEW_PIN,
    RECOVERY_UNLOCK
}

/**
 * Gorgeous Obsidian & Cyber Lime Keypad Dialog.
 * Refined modal design with specular border lighting and glowing feedback.
 */
@Composable
fun PinPadDialog(
    mode: PinDialogMode,
    errorMessage: String? = null,
    lockoutSeconds: Long = 0L,
    newRecoveryCode: String? = null,
    onPinSubmitted: (String) -> Unit,
    onRecoverySubmitted: (String) -> Unit = {},
    onDismiss: () -> Unit
) {
    var currentMode by remember { mutableStateOf(mode) }
    var enteredDigits by remember { mutableStateOf("") }
    var enteredRecoveryText by remember { mutableStateOf("") }
    val maxDigits = 4

    Dialog(onDismissRequest = onDismiss) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(32.dp))
                .background(Glassmorphism.ObsidianBg.copy(alpha = 0.94f))
                .background(
                    Brush.linearGradient(
                        listOf(
                            Color.White.copy(alpha = 0.08f),
                            Color.White.copy(alpha = 0.02f)
                        )
                    )
                )
                .border(
                    1.2.dp,
                    Brush.linearGradient(
                        listOf(
                            Color.White.copy(alpha = 0.35f),
                            Glassmorphism.CyberLime.copy(alpha = 0.20f),
                            Color.White.copy(alpha = 0.10f)
                        )
                    ),
                    RoundedCornerShape(32.dp)
                )
                .padding(24.dp)
        ) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                // Header Disc with Ambient Glow
                Box(
                    modifier = Modifier
                        .size(54.dp)
                        .clip(CircleShape)
                        .background(
                            Brush.linearGradient(
                                listOf(Color(0xFFA955FF), Color(0xFFEA51FF))
                            )
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.Lock,
                        contentDescription = "Lock",
                        tint = Color.White,
                        modifier = Modifier.size(24.dp)
                    )
                }

                // Title
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        text = when (currentMode) {
                            PinDialogMode.AUTHENTICATE_TO_STOP -> "Szülői Hitelesítés"
                            PinDialogMode.SETUP_NEW_PIN -> "Új PIN Beállítása"
                            PinDialogMode.RECOVERY_UNLOCK -> "Helyreállító Kód"
                        },
                        fontSize = 19.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color.White,
                        letterSpacing = (-0.3).sp
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = when (currentMode) {
                            PinDialogMode.AUTHENTICATE_TO_STOP -> "A védelem leállításához adja meg a 4-jegyű PIN-t."
                            PinDialogMode.SETUP_NEW_PIN -> "Válasszon egy új szülői PIN kódot a védelemhez."
                            PinDialogMode.RECOVERY_UNLOCK -> "Adja meg a vészhelyzeti 8-jegyű mesterkódot."
                        },
                        fontSize = 12.sp,
                        color = Color(0xFF94A3B8),
                        textAlign = TextAlign.Center
                    )
                }

                // If newly generated recovery code exists
                if (newRecoveryCode != null) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(Glassmorphism.CyberLime.copy(alpha = 0.08f))
                            .border(1.dp, Glassmorphism.CyberLime.copy(alpha = 0.40f), RoundedCornerShape(14.dp))
                            .padding(12.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(
                                text = "Mentse el a helyreállító kódot!",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                color = Glassmorphism.CyberLime
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = newRecoveryCode,
                                fontSize = 16.sp,
                                fontWeight = FontWeight.Bold,
                                fontFamily = FontFamily.Monospace,
                                color = Color.White,
                                letterSpacing = 2.sp
                            )
                        }
                    }
                }

                if (currentMode == PinDialogMode.RECOVERY_UNLOCK) {
                    OutlinedTextField(
                        value = enteredRecoveryText,
                        onValueChange = { enteredRecoveryText = it.uppercase() },
                        placeholder = { Text("XXXX-XXXX", color = Color(0xFF64748B)) },
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedTextColor = Color.White,
                            unfocusedTextColor = Color.White,
                            focusedBorderColor = Glassmorphism.ElectricCyan,
                            unfocusedBorderColor = Color.White.copy(alpha = 0.2f)
                        ),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = { currentMode = PinDialogMode.AUTHENTICATE_TO_STOP },
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Text("Vissza", color = Color(0xFF94A3B8))
                        }
                        Button(
                            onClick = { onRecoverySubmitted(enteredRecoveryText) },
                            colors = ButtonDefaults.buttonColors(containerColor = Glassmorphism.ElectricCyan),
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Text("Feloldás", color = Color.Black, fontWeight = FontWeight.Bold)
                        }
                    }
                } else {
                    // Glowing Dot Indicators
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                        modifier = Modifier.padding(vertical = 6.dp)
                    ) {
                        repeat(maxDigits) { index ->
                            val isFilled = index < enteredDigits.length
                            Box(
                                modifier = Modifier
                                    .size(16.dp)
                                    .clip(CircleShape)
                                    .background(
                                        if (isFilled) Glassmorphism.CyberLime else Color.Transparent
                                    )
                                    .border(
                                        width = 1.5.dp,
                                        color = if (isFilled) Glassmorphism.CyberLime else Color.White.copy(alpha = 0.25f),
                                        shape = CircleShape
                                    )
                            )
                        }
                    }

                    // Lockout / Error Banner
                    if (lockoutSeconds > 0) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .background(Glassmorphism.SunsetCoral.copy(alpha = 0.15f))
                                .border(1.dp, Glassmorphism.SunsetCoral.copy(alpha = 0.50f), RoundedCornerShape(10.dp))
                                .padding(horizontal = 12.dp, vertical = 6.dp)
                        ) {
                            Text(
                                text = "Biztonsági zárolás: próbálja újra ${lockoutSeconds} mp múlva",
                                color = Glassmorphism.SunsetCoral,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                textAlign = TextAlign.Center
                            )
                        }
                    } else if (errorMessage != null) {
                        Text(
                            text = errorMessage,
                            color = Glassmorphism.SunsetCoral,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            textAlign = TextAlign.Center
                        )
                    }

                    // Keypad
                    val keypadItems = listOf(
                        listOf(Pair("1", ""), Pair("2", "ABC"), Pair("3", "DEF")),
                        listOf(Pair("4", "GHI"), Pair("5", "JKL"), Pair("6", "MNO")),
                        listOf(Pair("7", "PQRS"), Pair("8", "TUV"), Pair("9", "WXYZ")),
                        listOf(Pair("CANCEL", ""), Pair("0", "+"), Pair("BACK", ""))
                    )

                    Column(
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        keypadItems.forEach { row ->
                            Row(
                                horizontalArrangement = Arrangement.SpaceEvenly,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                row.forEach { (digit, subtext) ->
                                    when (digit) {
                                        "CANCEL" -> {
                                            TextButton(
                                                onClick = onDismiss,
                                                modifier = Modifier.size(64.dp)
                                            ) {
                                                Text("Mégse", color = Color(0xFF94A3B8), fontSize = 12.sp)
                                            }
                                        }
                                        "BACK" -> {
                                            IconButton(
                                                onClick = {
                                                    if (enteredDigits.isNotEmpty()) {
                                                        enteredDigits = enteredDigits.dropLast(1)
                                                    }
                                                },
                                                modifier = Modifier.size(64.dp)
                                            ) {
                                                Icon(
                                                    imageVector = Icons.AutoMirrored.Filled.Backspace,
                                                    contentDescription = "Backspace",
                                                    tint = Color(0xFF94A3B8)
                                                )
                                            }
                                        }
                                        else -> {
                                            GlassKeypadButton(
                                                digit = digit,
                                                subtext = subtext,
                                                enabled = lockoutSeconds == 0L,
                                                onClick = {
                                                    if (enteredDigits.length < maxDigits) {
                                                        val updated = enteredDigits + digit
                                                        enteredDigits = updated
                                                        if (updated.length == maxDigits) {
                                                            onPinSubmitted(updated)
                                                            enteredDigits = ""
                                                        }
                                                    }
                                                }
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    if (currentMode == PinDialogMode.AUTHENTICATE_TO_STOP) {
                        TextButton(
                            onClick = { currentMode = PinDialogMode.RECOVERY_UNLOCK },
                            modifier = Modifier.padding(top = 2.dp)
                        ) {
                            Text(
                                text = "Elfelejtett PIN kód?",
                                color = Glassmorphism.ElectricCyan,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun GlassKeypadButton(
    digit: String,
    subtext: String,
    enabled: Boolean,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .size(64.dp)
            .clip(CircleShape)
            .background(Color.White.copy(alpha = 0.05f))
            .border(
                1.dp,
                Brush.linearGradient(
                    listOf(
                        Color.White.copy(alpha = 0.20f),
                        Color.White.copy(alpha = 0.04f)
                    )
                ),
                CircleShape
            )
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Text(
                text = digit,
                fontSize = 21.sp,
                fontWeight = FontWeight.Bold,
                color = if (enabled) Color.White else Color(0xFF4B5563)
            )
            if (subtext.isNotEmpty()) {
                Text(
                    text = subtext,
                    fontSize = 8.sp,
                    fontWeight = FontWeight.Medium,
                    color = if (enabled) Color(0xFF94A3B8) else Color(0xFF4B5563)
                )
            }
        }
    }
}
