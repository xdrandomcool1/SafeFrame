package com.childsafety.engine.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Backspace
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.childsafety.engine.R
import com.childsafety.engine.ui.rememberHaptics
import com.childsafety.engine.ui.theme.Sf

const val PIN_LENGTH = 4

/**
 * Calm numeric keypad: title, dots, optional message, 3x4 keys (64dp circles).
 * The caller owns the entered digits so it can verify or confirm.
 */
@Composable
fun PinPad(
    title: String,
    entered: String,
    onChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    message: String? = null,
    messageIsError: Boolean = false,
    enabled: Boolean = true
) {
    val haptics = rememberHaptics()
    // A wrong or mismatched PIN is felt as well as read.
    LaunchedEffect(message, messageIsError) { if (message != null && messageIsError) haptics.reject() }
    Column(
        modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(title, style = MaterialTheme.typography.titleMedium, color = Sf.colors.ink, textAlign = TextAlign.Center)
        Spacer(Modifier.height(20.dp))
        val dotsLabel = stringResource(R.string.pin_dots_a11y, entered.length, PIN_LENGTH)
        Row(
            horizontalArrangement = Arrangement.spacedBy(18.dp),
            modifier = Modifier.semantics { contentDescription = dotsLabel }
        ) {
            repeat(PIN_LENGTH) { i ->
                val filled = i < entered.length
                Box(
                    Modifier
                        .size(14.dp)
                        .clip(CircleShape)
                        .background(if (filled) Sf.colors.ink else Sf.colors.surface)
                        .border(1.5.dp, Sf.colors.ink.copy(alpha = if (filled) 1f else 0.35f), CircleShape)
                )
            }
        }
        Spacer(Modifier.height(14.dp))
        Text(
            message ?: " ",
            style = MaterialTheme.typography.bodySmall,
            color = if (messageIsError) Sf.colors.serious else Sf.colors.secondary,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .padding(horizontal = 24.dp)
                .semantics { liveRegion = LiveRegionMode.Polite }
        )
        Spacer(Modifier.height(18.dp))
        val keys = listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "", "0", "<")
        val deleteLabel = stringResource(R.string.pin_delete)
        keys.chunked(3).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(24.dp), modifier = Modifier.padding(vertical = 7.dp)) {
                row.forEach { key ->
                    when (key) {
                        "" -> Spacer(Modifier.size(72.dp))
                        "<" -> Box(
                            Modifier
                                .size(72.dp)
                                .clip(CircleShape)
                                .clickable(enabled = enabled && entered.isNotEmpty(), role = Role.Button) {
                                    haptics.tick()
                                    onChange(entered.dropLast(1))
                                },
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(Icons.AutoMirrored.Outlined.Backspace, contentDescription = deleteLabel, tint = Sf.colors.ink)
                        }
                        else -> Box(
                            Modifier
                                .size(72.dp)
                                .clip(CircleShape)
                                .background(Sf.colors.surface)
                                .clickable(enabled = enabled && entered.length < PIN_LENGTH, role = Role.Button) {
                                    haptics.tick()
                                    onChange(entered + key)
                                },
                            contentAlignment = Alignment.Center
                        ) {
                            Text(key, fontSize = 28.sp, color = Sf.colors.ink)
                        }
                    }
                }
            }
        }
    }
}
