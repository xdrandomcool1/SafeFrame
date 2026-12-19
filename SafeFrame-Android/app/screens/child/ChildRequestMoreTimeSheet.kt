package com.childsafety.engine.ui.child

import androidx.compose.runtime.remember
import androidx.compose.runtime.LaunchedEffect
import com.childsafety.engine.sync.FamilyActions
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.MenuBook
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Movie
import androidx.compose.material.icons.outlined.MusicNote
import androidx.compose.material.icons.outlined.Remove
import androidx.compose.material.icons.outlined.SportsEsports
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.childsafety.engine.R
import com.childsafety.engine.family.FamilyStore
import com.childsafety.engine.family.RequestReason
import com.childsafety.engine.family.TimeRequest
import com.childsafety.engine.ui.components.GlassChip
import com.childsafety.engine.ui.components.PrimaryButton
import com.childsafety.engine.ui.minutesPlural
import com.childsafety.engine.ui.theme.Sf
import com.childsafety.engine.ui.theme.SfPalette
import com.childsafety.engine.ui.theme.SfIcons
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.foundation.layout.offset
import kotlin.math.roundToInt

private val QUICK_MINUTES = listOf(10, 15, 30, 45, 60)

/** 2.8.0 (idea 106): the one-tap request at the top of the sheet. */
private const val QUICK_ONE_TAP_MINUTES = 15

/**
 * "Mennyi időt kérsz?" (Figma 10:172): the child picks any amount (5–120 min, 5-min steps)
 * with the stepper, the slider or a chip, and optionally one reason from a fixed list.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun RequestTimeSheet(onDismiss: () -> Unit) {
    var minutes by rememberSaveable { mutableIntStateOf(15) }
    // Every 5-minute step is felt, whichever control moved it (stepper, slider, chips).
    val haptics = com.childsafety.engine.ui.rememberHaptics()
    var lastFelt by remember { mutableIntStateOf(minutes) }
    LaunchedEffect(minutes) { if (minutes != lastFelt) { lastFelt = minutes; haptics.tick() } }
    var reason by rememberSaveable { mutableStateOf<RequestReason?>(null) }

    GlassSheet(onDismiss) {
        // 2.8.0 (idea 104): with the extra one-tap row the sheet can outgrow a short screen at
        // 1.3x font scale, so it scrolls instead of clipping the send button.
        Column(Modifier.verticalScroll(rememberScrollState())) {
            Text(stringResource(R.string.child_ask_title), style = MaterialTheme.typography.headlineSmall.copy(fontSize = 24.sp, lineHeight = 28.sp), color = Sf.colors.ink)
            Spacer(Modifier.height(SheetGap))
            // 2.8.0 (idea 106): the fastest way out of the sheet: one tap, 15 minutes, no reason.
            val quickA11y = stringResource(R.string.child28_quick15_a11y)
            PrimaryButton(
                text = stringResource(R.string.child28_quick15),
                icon = SfIcons.Plus26,
                onClick = {
                    FamilyActions.requestMoreTime(QUICK_ONE_TAP_MINUTES, null)
                    onDismiss()
                },
                modifier = Modifier.semantics(mergeDescendants = true) { contentDescription = quickA11y }
            )
            Spacer(Modifier.height(12.dp))
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Box(Modifier.weight(1f).height(1.dp).background(SfPalette.Line2))
                Text(stringResource(R.string.child28_or_custom), style = Sf.label.copy(fontSize = 12.sp), color = Sf.colors.muted)
                Box(Modifier.weight(1f).height(1.dp).background(SfPalette.Line2))
            }
            Spacer(Modifier.height(SheetGap))
            MinuteStepper(minutes) { minutes = it }
            Spacer(Modifier.height(SheetGap))
            MinuteSlider(minutes) { minutes = it }
            Spacer(Modifier.height(SheetGap))
            MinuteChips(selected = minutes, options = QUICK_MINUTES) { minutes = it }
            Spacer(Modifier.height(SheetGap))
            Text(stringResource(R.string.ask_reason_title), style = MaterialTheme.typography.bodyLarge.copy(fontSize = 15.sp, lineHeight = 18.sp, fontWeight = FontWeight.Medium), color = Sf.text70)
            Spacer(Modifier.height(SheetGap))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                RequestReason.entries.forEach { r ->
                    GlassChip(reasonLabel(r), selected = reason == r, onClick = { reason = if (reason == r) null else r }, icon = reasonIcon(r))
                }
            }
            Spacer(Modifier.height(SheetGap))
            PrimaryButton(
                text = stringResource(R.string.ask_send, minutesPlural(minutes)),
                icon = SfIcons.Send,
                onClick = {
                    FamilyActions.requestMoreTime(minutes, reason)
                    onDismiss()
                }
            )
        }
    }
}

/** Figma 10:172: column gap between sheet items. */
private val SheetGap = 20.dp

/** Bottom sheet from Figma: #1A1C2C at 88 %, top radius 36, left-aligned grabber, 45 % scrim. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GlassSheet(onDismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = SfPalette.Sheet,
        scrimColor = Color.Black.copy(alpha = 0.45f),
        shape = RoundedCornerShape(topStart = 36.dp, topEnd = 36.dp),
        dragHandle = {
            Box(Modifier.fillMaxWidth().padding(start = 24.dp, top = 14.dp)) {
                Box(
                    Modifier
                        .size(32.dp, 4.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .background(SfPalette.Terra.copy(alpha = 0.7f))
                )
            }
        },
        // Edge to edge: the sheet runs under the navigation bar; the content pads itself.
        windowInsets = WindowInsets(0)
    ) {
        // 2.16: the sheet's blocks rise in after it slides up (one entrance clock per sheet).
        val entrance = com.childsafety.engine.ui.components.rememberEntranceClock()
        androidx.compose.runtime.CompositionLocalProvider(com.childsafety.engine.ui.components.LocalEntrance provides entrance) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 24.dp)
                    .padding(top = 20.dp, bottom = 36.dp),
                content = content
            )
        }
    }
}

@Composable
private fun reasonIcon(reason: RequestReason): ImageVector = when (reason) {
    RequestReason.HOMEWORK -> SfIcons.Book16
    RequestReason.FINISH_GAME -> Icons.Outlined.SportsEsports
    RequestReason.TALKING -> SfIcons.Chat16
    RequestReason.MUSIC_SPORT -> SfIcons.Music16
    RequestReason.READING -> SfIcons.Book16
    RequestReason.FAMILY -> Icons.Outlined.Home
    RequestReason.MOVIE -> Icons.Outlined.Movie
}

/** Quick amounts as number chips; a custom amount appears selected in its sorted place, labelled ones ("Csak 10") last. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MinuteChips(selected: Int, options: List<Int>, labels: Map<Int, String> = emptyMap(), onSelect: (Int) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        (options + selected).distinct().sortedWith(compareBy({ it in labels }, { it })).forEach { m ->
            val spoken = minutesPlural(m)
            GlassChip(
                text = labels[m] ?: "$m",
                selected = selected == m,
                onClick = { onSelect(m) },
                modifier = Modifier.semantics { contentDescription = spoken }
            )
        }
    }
}

/** − [ 25 perc ] + in 5-minute steps; shared by the child sheet and the parent's approval sheet. */
@Composable
fun MinuteStepper(minutes: Int, prefix: String = "", unit: String = stringResource(R.string.unit_minutes), round: Boolean = false, onChange: (Int) -> Unit) {
    val less = stringResource(R.string.a11y_less_minutes)
    val more = stringResource(R.string.a11y_more_minutes)
    val spoken = minutesPlural(minutes)
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
        StepButton(SfIcons.Minus26, less, minutes > TimeRequest.MIN_MINUTES, round) {
            onChange((minutes - TimeRequest.STEP_MINUTES).coerceAtLeast(TimeRequest.MIN_MINUTES))
        }
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.semantics(mergeDescendants = true) {
                contentDescription = spoken
                liveRegion = LiveRegionMode.Polite
            }
        ) {
            Text("$prefix$minutes", style = MaterialTheme.typography.displayLarge.copy(fontSize = 64.sp, lineHeight = 68.sp, fontWeight = FontWeight.Medium, letterSpacing = (-1).sp), color = Sf.colors.ink, modifier = Modifier.offset(y = 3.dp))
            Text(unit, style = MaterialTheme.typography.bodyLarge.copy(fontSize = 16.sp, lineHeight = 19.sp, fontWeight = FontWeight.Medium), color = Sf.colors.secondary)
        }
        StepButton(SfIcons.Plus26, more, minutes < TimeRequest.MAX_MINUTES, round) {
            onChange((minutes + TimeRequest.STEP_MINUTES).coerceAtMost(TimeRequest.MAX_MINUTES))
        }
    }
}

@Composable
private fun StepButton(icon: ImageVector, label: String, enabled: Boolean, round: Boolean, onClick: () -> Unit) {
    val shape = if (round) RoundedCornerShape(percent = 50) else RoundedCornerShape(22.dp)
    Box(
        Modifier
            .size(64.dp)
            .alpha(if (enabled) 1f else 0.4f)
            .clip(shape)
            .background(SfPalette.Raised)
            .then(if (round) Modifier.border(1.dp, SfPalette.Hairline, shape) else Modifier)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center
    ) {
        Icon(icon, contentDescription = null, tint = Sf.colors.ink, modifier = Modifier.size(26.dp))
    }
}

/**
 * Figma's slider: 16 dp track, Mint→Blue filled part, a 4×44 white bar as the thumb with a
 * 6 dp gap on each side. Exposes TalkBack range info and accepts setProgress.
 */
@Composable
fun MinuteSlider(minutes: Int, onChange: (Int) -> Unit) {
    val min = TimeRequest.MIN_MINUTES
    val max = TimeRequest.MAX_MINUTES
    val step = TimeRequest.STEP_MINUTES
    val change by rememberUpdatedState(onChange)
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val spoken = minutesPlural(minutes)
    fun snap(fraction: Float): Int {
        val f = (if (rtl) 1f - fraction else fraction).coerceIn(0f, 1f)
        return ((min + f * (max - min)) / step).roundToInt() * step
    }
    Canvas(
        Modifier
            .fillMaxWidth()
            .height(44.dp)
            .semantics {
                contentDescription = spoken
                progressBarRangeInfo = ProgressBarRangeInfo(minutes.toFloat(), min.toFloat()..max.toFloat(), (max - min) / step - 1)
                setProgress { v -> change((v / step).roundToInt() * step); true }
            }
            .pointerInput(Unit) { detectTapGestures { change(snap(it.x / size.width)) } }
            .pointerInput(Unit) { detectHorizontalDragGestures { c, _ -> change(snap(c.position.x / size.width)) } }
    ) {
        val track = 16.dp.toPx()
        val gap = 6.dp.toPx()
        val thumbW = 4.dp.toPx()
        val f = (minutes - min) / (max - min).toFloat()
        val x = (if (rtl) 1f - f else f) * (size.width - thumbW) + thumbW / 2
        val top = (size.height - track) / 2
        val r = CornerRadius(track / 2)
        val leftEnd = (x - thumbW / 2 - gap).coerceAtLeast(0f)
        val rightStart = (x + thumbW / 2 + gap).coerceAtMost(size.width)
        val (filledFrom, filledTo, restFrom, restTo) =
            if (rtl) listOf(rightStart, size.width, 0f, leftEnd) else listOf(0f, leftEnd, rightStart, size.width)
        if (restTo - restFrom > 0f) drawRoundRect(SfPalette.Raised, Offset(restFrom, top), Size(restTo - restFrom, track), r)
        if (filledTo - filledFrom > 0f) {
            drawRoundRect(SfPalette.Primary, Offset(filledFrom, top), Size(filledTo - filledFrom, track), r)
        }
        drawRoundRect(SfPalette.Ink, Offset(x - thumbW / 2, 0f), Size(thumbW, size.height), CornerRadius(thumbW / 2))
    }
}

@Composable
fun reasonLabel(reason: RequestReason): String = stringResource(
    when (reason) {
        RequestReason.HOMEWORK -> R.string.reason_homework
        RequestReason.FINISH_GAME -> R.string.reason_finish_game
        RequestReason.TALKING -> R.string.reason_talking
        RequestReason.MUSIC_SPORT -> R.string.reason_music_sport
        RequestReason.READING -> R.string.reason_reading
        RequestReason.FAMILY -> R.string.reason_family
        RequestReason.MOVIE -> R.string.reason_movie
    }
)
