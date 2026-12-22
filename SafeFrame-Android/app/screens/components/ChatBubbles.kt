package com.childsafety.engine.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import com.childsafety.engine.R
import com.childsafety.engine.ui.rememberHaptics
import com.childsafety.engine.ui.theme.Sf
import com.childsafety.engine.ui.theme.SfIcons
import com.childsafety.engine.ui.theme.SfPalette

/** One line of a conversation, ready to draw. [highlight] tints the dispatcher's messages. */
data class ChatLine(val id: String, val who: String, val time: String, val text: String, val mine: Boolean, val highlight: Boolean = false)

/** How many messages stay open; the older ones wait behind one tap. */
private const val RECENT_MESSAGES = 4

/**
 * The one look of every conversation in the app (SOS and dispatcher, child and parent): own
 * messages on the right in the contrasting pill colour, the others on the left. Only the last few
 * are open, so a long chat never pushes the rest of the page away. No motion of its own.
 */
@Composable
fun ChatThread(lines: List<ChatLine>, modifier: Modifier = Modifier) {
    var all by rememberSaveable { mutableStateOf(false) }
    val shown = if (all) lines else lines.takeLast(RECENT_MESSAGES)
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (shown.size < lines.size) {
            SecondaryButton(stringResource(R.string.chat_earlier, lines.size - shown.size), onClick = { all = true }, color = Sf.colors.secondary)
        }
        shown.forEach { ChatBubble(it) }
    }
}

@Composable
private fun ChatBubble(line: ChatLine) {
    val onPaper = !Sf.colors.isDark
    val fill = when {
        line.mine -> if (onPaper) SfPalette.PaperInk else SfPalette.Pill
        line.highlight -> Sf.colors.accentSoft
        else -> Sf.colors.raised
    }
    val ink = if (line.mine) (if (onPaper) SfPalette.Paper else SfPalette.OnPill) else Sf.colors.ink
    val shape = RoundedCornerShape(
        topStart = 18.dp, topEnd = 18.dp,
        bottomStart = if (line.mine) 18.dp else 5.dp, bottomEnd = if (line.mine) 5.dp else 18.dp
    )
    Column(
        Modifier.fillMaxWidth().semantics(mergeDescendants = true) {},
        horizontalAlignment = if (line.mine) Alignment.End else Alignment.Start
    ) {
        Text(
            "${line.who} · ${line.time}", style = MaterialTheme.typography.labelSmall, color = Sf.colors.muted,
            modifier = Modifier.padding(start = 4.dp, end = 4.dp, bottom = 4.dp)
        )
        Text(
            line.text, style = MaterialTheme.typography.bodyLarge, color = ink,
            modifier = Modifier.widthIn(max = 280.dp).clip(shape).background(fill).padding(horizontal = 14.dp, vertical = 9.dp)
        )
    }
}

/**
 * The message field with its round send button. Works on forest and sand cards alike; the button
 * lights up in terracotta once there is something to send.
 */
@Composable
fun ChatComposer(
    value: String,
    onValueChange: (String) -> Unit,
    hint: String,
    sendLabel: String,
    onSend: () -> Unit,
    modifier: Modifier = Modifier,
    busy: Boolean = false
) {
    val haptics = rememberHaptics()
    val interaction = remember { MutableInteractionSource() }
    val ready = value.isNotBlank() && !busy
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom) {
        SfTextField(value, onValueChange, hint, Modifier.weight(1f), maxLines = 3)
        Spacer(Modifier.width(8.dp))
        Box(
            Modifier.size(48.dp).pressScale(interaction, 0.92f).clip(CircleShape)
                .background(if (ready) SfPalette.Button else Sf.colors.raised)
                .clickable(interaction, androidx.compose.material.ripple.rememberRipple(), enabled = ready, role = Role.Button) { haptics.tap(); onSend() }
                .semantics { contentDescription = sendLabel },
            contentAlignment = Alignment.Center
        ) {
            Icon(SfIcons.Send, contentDescription = null, tint = if (ready) SfPalette.OnButton else Sf.colors.muted, modifier = Modifier.size(20.dp))
        }
    }
}

/** A text field in the site's style: a soft, fully rounded well that follows the card it is on. */
@Composable
fun SfTextField(
    value: String,
    onValueChange: (String) -> Unit,
    hint: String,
    modifier: Modifier = Modifier,
    maxLines: Int = 1,
    textStyle: androidx.compose.ui.text.TextStyle = MaterialTheme.typography.bodyLarge,
    keyboardOptions: KeyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
    keyboardActions: androidx.compose.foundation.text.KeyboardActions = androidx.compose.foundation.text.KeyboardActions.Default
) {
    val shape = RoundedCornerShape(24.dp)
    BasicTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier,
        textStyle = textStyle.copy(color = Sf.colors.ink),
        cursorBrush = SolidColor(Sf.colors.accent),
        singleLine = maxLines == 1,
        maxLines = maxLines,
        keyboardOptions = keyboardOptions,
        keyboardActions = keyboardActions,
        decorationBox = { field ->
            Box(
                Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(shape).background(Sf.colors.raised)
                    .border(1.dp, if (Sf.colors.isDark) SfPalette.Line2 else Sf.colors.separator, shape)
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                contentAlignment = Alignment.CenterStart
            ) {
                if (value.isEmpty()) Text(hint, style = textStyle, color = Sf.colors.muted)
                field()
            }
        }
    )
}
