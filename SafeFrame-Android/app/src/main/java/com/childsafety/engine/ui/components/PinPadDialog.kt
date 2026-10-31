package com.childsafety.engine.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Backspace
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.childsafety.engine.ui.theme.SafeFrameBrushes
import com.childsafety.engine.ui.theme.SafeFrameColors
import com.childsafety.engine.ui.theme.SafeFrameFonts
import com.childsafety.engine.ui.theme.SafeFrameTypography
import com.childsafety.engine.ui.theme.SlideButton

enum class PinDialogMode {
    AUTHENTICATE_TO_STOP,
    SETUP_NEW_PIN,
    RECOVERY_UNLOCK
}

/**
 * PIN pad dialog in the lab style: deep glass sheet, Unbounded digits, gradient PIN dots.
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
    val sheet = RoundedCornerShape(28.dp)

    Dialog(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(sheet)
                .background(Brush.verticalGradient(listOf(SafeFrameColors.Bg2, SafeFrameColors.Bg)))
                .border(1.dp, SafeFrameColors.Line, sheet)
                .verticalScroll(rememberScrollState())
                .padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Box(
                Modifier
                    .size(52.dp)
                    .clip(CircleShape)
                    .background(Brush.radialGradient(listOf(SafeFrameColors.Violet.copy(alpha = 0.45f), SafeFrameColors.VioletDeep.copy(alpha = 0.15f))))
                    .border(1.dp, SafeFrameColors.Line, CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Icon(Icons.Default.Lock, contentDescription = "Lock", tint = SafeFrameColors.White, modifier = Modifier.size(22.dp))
            }

            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = when (currentMode) {
                        PinDialogMode.AUTHENTICATE_TO_STOP -> "Szülői Hitelesítés"
                        PinDialogMode.SETUP_NEW_PIN -> "Új PIN Beállítása"
                        PinDialogMode.RECOVERY_UNLOCK -> "Helyreállító Kód"
                    },
                    style = SafeFrameTypography.TitleM.copy(fontSize = 18.sp),
                    textAlign = TextAlign.Center
                )
                Text(
                    text = when (currentMode) {
                        PinDialogMode.AUTHENTICATE_TO_STOP -> "A védelem leállításához adja meg a 4-jegyű PIN-t."
                        PinDialogMode.SETUP_NEW_PIN -> "Válasszon egy új szülői PIN kódot a védelemhez."
                        PinDialogMode.RECOVERY_UNLOCK -> "Adja meg a vészhelyzeti 8-jegyű mesterkódot."
                    },
                    style = SafeFrameTypography.Body.copy(fontSize = 12.sp, lineHeight = 18.sp),
                    textAlign = TextAlign.Center
                )
            }

            if (newRecoveryCode != null) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(SafeFrameColors.Cyan.copy(alpha = 0.06f))
                        .border(1.dp, SafeFrameColors.Cyan.copy(alpha = 0.3f), RoundedCornerShape(14.dp))
                        .padding(12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text("Mentse el a helyreállító kódot!".uppercase(), style = SafeFrameTypography.Micro.copy(color = SafeFrameColors.Cyan))
                    Text(
                        newRecoveryCode,
                        style = SafeFrameTypography.Value.copy(fontSize = 18.sp, fontFamily = SafeFrameFonts.SpaceMono, letterSpacing = 0.12.em)
                    )
                }
            }

            if (currentMode == PinDialogMode.RECOVERY_UNLOCK) {
                OutlinedTextField(
                    value = enteredRecoveryText,
                    onValueChange = { enteredRecoveryText = it.uppercase() },
                    placeholder = { Text("XXXX-XXXX", style = SafeFrameTypography.Body) },
                    textStyle = SafeFrameTypography.BodyStrong.copy(fontSize = 16.sp, letterSpacing = 0.12.em),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedTextColor = SafeFrameColors.White,
                        unfocusedTextColor = SafeFrameColors.White,
                        focusedBorderColor = SafeFrameColors.Cyan,
                        unfocusedBorderColor = SafeFrameColors.Line,
                        cursorColor = SafeFrameColors.Cyan
                    ),
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters),
                    shape = RoundedCornerShape(16.dp),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                if (errorMessage != null) {
                    Text(errorMessage, style = SafeFrameTypography.BodyStrong.copy(color = SafeFrameColors.Danger, fontSize = 12.sp))
                }
                SlideButton(
                    text = "Feloldás",
                    onClick = { onRecoverySubmitted(enteredRecoveryText) },
                    accent = SafeFrameColors.Cyan,
                    modifier = Modifier.fillMaxWidth()
                )
                PadTextButton("Vissza") { currentMode = PinDialogMode.AUTHENTICATE_TO_STOP }
            } else {
                // PIN dots
                Row(horizontalArrangement = Arrangement.spacedBy(18.dp), modifier = Modifier.padding(vertical = 4.dp)) {
                    repeat(maxDigits) { index ->
                        val filled = index < enteredDigits.length
                        Box(
                            Modifier
                                .size(14.dp)
                                .clip(CircleShape)
                                .background(if (filled) SafeFrameBrushes.Accent else Brush.linearGradient(listOf(SafeFrameColors.GlassStrong, SafeFrameColors.GlassStrong)))
                                .border(1.dp, if (filled) SafeFrameColors.Cyan else SafeFrameColors.Line, CircleShape)
                        )
                    }
                }

                if (lockoutSeconds > 0) {
                    Text(
                        "Biztonsági zárolás: próbálja újra ${lockoutSeconds} mp múlva",
                        style = SafeFrameTypography.BodyStrong.copy(color = SafeFrameColors.Danger, fontSize = 11.sp),
                        textAlign = TextAlign.Center
                    )
                } else if (errorMessage != null) {
                    Text(errorMessage, style = SafeFrameTypography.BodyStrong.copy(color = SafeFrameColors.Danger, fontSize = 12.sp), textAlign = TextAlign.Center)
                }

                val keypadItems = listOf(
                    listOf("1" to "", "2" to "ABC", "3" to "DEF"),
                    listOf("4" to "GHI", "5" to "JKL", "6" to "MNO"),
                    listOf("7" to "PQRS", "8" to "TUV", "9" to "WXYZ"),
                    listOf("CANCEL" to "", "0" to "+", "BACK" to "")
                )
                Column(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                    keypadItems.forEach { row ->
                        Row(horizontalArrangement = Arrangement.SpaceEvenly, modifier = Modifier.fillMaxWidth()) {
                            row.forEach { (digit, subtext) ->
                                when (digit) {
                                    "CANCEL" -> PadTextButton("Mégse", Modifier.size(width = 76.dp, height = 64.dp), onClick = onDismiss)
                                    "BACK" -> Box(
                                        Modifier
                                            .size(64.dp)
                                            .clip(CircleShape)
                                            .clickable(role = Role.Button) {
                                                if (enteredDigits.isNotEmpty()) enteredDigits = enteredDigits.dropLast(1)
                                            }
                                            .semantics { contentDescription = "Backspace" },
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(Icons.AutoMirrored.Filled.Backspace, contentDescription = null, tint = SafeFrameColors.Muted)
                                    }
                                    else -> GlassKeypadButton(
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

                if (currentMode == PinDialogMode.AUTHENTICATE_TO_STOP) {
                    PadTextButton("Elfelejtett PIN kód?", color = SafeFrameColors.Cyan) { currentMode = PinDialogMode.RECOVERY_UNLOCK }
                }
            }
        }
    }
}

@Composable
private fun PadTextButton(
    label: String,
    modifier: Modifier = Modifier,
    color: androidx.compose.ui.graphics.Color = SafeFrameColors.Muted,
    onClick: () -> Unit
) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(24.dp))
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 4.dp, vertical = 14.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            label.uppercase(),
            style = SafeFrameTypography.Micro.copy(color = color, fontSize = 10.sp, letterSpacing = 0.1.em),
            textAlign = TextAlign.Center,
            maxLines = 1,
            softWrap = false
        )
    }
}

@Composable
fun GlassKeypadButton(
    digit: String,
    subtext: String,
    enabled: Boolean,
    onClick: () -> Unit
) {
    Column(
        modifier = Modifier
            .size(64.dp)
            .clip(CircleShape)
            .background(SafeFrameColors.Glass)
            .border(1.dp, SafeFrameColors.Line, CircleShape)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Text(
            digit,
            style = SafeFrameTypography.ValueS.copy(
                fontFamily = SafeFrameFonts.Unbounded,
                color = if (enabled) SafeFrameColors.White else SafeFrameColors.Faint
            )
        )
        if (subtext.isNotEmpty()) {
            Text(subtext, style = SafeFrameTypography.Micro.copy(fontSize = 8.sp, letterSpacing = 0.1.em))
        }
    }
}
