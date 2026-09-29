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
                .background(Color(0xFF0F131D).copy(alpha = 0.90f))
                .background(
                    Brush.linearGradient(
                        listOf(
                            Color.White.copy(alpha = 0.12f),
                            Color.White.copy(alpha = 0.02f)
                        )
                    )
                )
                .border(
                    1.5.dp,
                    Brush.linearGradient(
                        listOf(
                            Color.White.copy(alpha = 0.45f),
                            Color.White.copy(alpha = 0.08f),
                            Color.White.copy(alpha = 0.20f)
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
                // Header Glass Disc
                Box(
                    modifier = Modifier
                        .size(54.dp)
                        .clip(CircleShape)
                        .background(Color.White.copy(alpha = 0.08f))
                        .border(1.dp, Color.White.copy(alpha = 0.20f), CircleShape),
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
                        fontSize = 18.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = Color.White
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = when (currentMode) {
                            PinDialogMode.AUTHENTICATE_TO_STOP -> "A védelem leállításához adja meg a 4-jegyű PIN-t."
                            PinDialogMode.SETUP_NEW_PIN -> "Válasszon egy új szülői PIN kódot."
                            PinDialogMode.RECOVERY_UNLOCK -> "Adja meg a vészhelyzeti 8-jegyű kódot."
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
                            .clip(RoundedCornerShape(12.dp))
                            .background(Color(0xFF064E3B).copy(alpha = 0.5f))
                            .border(1.dp, Color(0xFF10B981).copy(alpha = 0.6f), RoundedCornerShape(12.dp))
                            .padding(12.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(
                                text = "Mentse el a helyreállító kódot!",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = Color(0xFF6EE7B7)
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = newRecoveryCode,
                                fontSize = 16.sp,
                                fontWeight = FontWeight.Bold,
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
                            focusedBorderColor = Color(0xFF818CF8),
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
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("Vissza", color = Color(0xFF94A3B8))
                        }
                        Button(
                            onClick = { onRecoverySubmitted(enteredRecoveryText) },
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF4F46E5)),
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("Feloldás", color = Color.White)
                        }
                    }
                } else {
                    // Dot Indicators
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                        modifier = Modifier.padding(vertical = 4.dp)
                    ) {
                        repeat(maxDigits) { index ->
                            val isFilled = index < enteredDigits.length
                            Box(
                                modifier = Modifier
                                    .size(15.dp)
                                    .clip(CircleShape)
                                    .background(if (isFilled) Color(0xFF818CF8) else Color.Transparent)
                                    .border(
                                        width = 1.5.dp,
                                        color = if (isFilled) Color(0xFF818CF8) else Color.White.copy(alpha = 0.3f),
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
                                .background(Color(0xFF4C0519).copy(alpha = 0.6f))
                                .border(1.dp, Color(0xFFF43F5E).copy(alpha = 0.6f), RoundedCornerShape(10.dp))
                                .padding(horizontal = 12.dp, vertical = 6.dp)
                        ) {
                            Text(
                                text = "Biztonsági zárolás: próbálja újra ${lockoutSeconds} mp múlva",
                                color = Color(0xFFFECDD3),
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Medium,
                                textAlign = TextAlign.Center
                            )
                        }
                    } else if (errorMessage != null) {
                        Text(
                            text = errorMessage,
                            color = Color(0xFFF87171),
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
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
                                color = Color(0xFF818CF8),
                                fontSize = 12.sp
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
            .background(Color.White.copy(alpha = 0.06f))
            .border(
                1.dp,
                Brush.linearGradient(
                    listOf(
                        Color.White.copy(alpha = 0.30f),
                        Color.White.copy(alpha = 0.05f)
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
                fontSize = 20.sp,
                fontWeight = FontWeight.SemiBold,
                color = if (enabled) Color.White else Color(0xFF4B5563)
            )
            if (subtext.isNotEmpty()) {
                Text(
                    text = subtext,
                    fontSize = 8.sp,
                    fontWeight = FontWeight.Normal,
                    color = if (enabled) Color(0xFF94A3B8) else Color(0xFF4B5563)
                )
            }
        }
    }
}
