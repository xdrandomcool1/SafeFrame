package com.childsafety.engine.ui.components

import com.childsafety.engine.ui.rememberHaptics
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.childsafety.engine.family.Severity
import com.childsafety.engine.ui.theme.Sf
import com.childsafety.engine.ui.theme.SfIcons
import com.childsafety.engine.ui.theme.SfPalette
import com.childsafety.engine.ui.theme.surface
import com.childsafety.engine.ui.theme.frame
import com.childsafety.engine.ui.theme.paper
import com.childsafety.engine.ui.theme.PaperColors
import com.childsafety.engine.ui.theme.LocalSf
import androidx.compose.runtime.CompositionLocalProvider
import kotlinx.coroutines.delay

/** Room at the end of a scrolling page (the tab bar is docked below the page, not over it). */
val FloatingBarClearance = 24.dp

/**
 * Scrollable page with a large title on the aurora (drawn by AppRoot behind everything).
 * [eyebrow] is the small line above the title ("Péntek, okt. 31."), [trailing] sits beside it.
 */
@Composable
fun Page(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    eyebrow: String? = null,
    titleSize: Int = 44,
    /** Space between the header and the first item. */
    headerGap: Dp = 20.dp,
    trailing: (@Composable () -> Unit)? = null,
    /** Sub-pages show a back row ("‹ Beállítások") above the title. */
    backLabel: String? = null,
    onBack: (() -> Unit)? = null,
    bottomPadding: PaddingValues = PaddingValues(bottom = FloatingBarClearance),
    content: @Composable ColumnScope.() -> Unit
) {
    Column(
        modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .statusBarsPadding()
            .padding(bottomPadding)
    ) {
        Column(
            Modifier
                .widthIn(max = 640.dp)
                .align(Alignment.CenterHorizontally)
                .padding(horizontal = Sf.gutter)
        ) {
            if (onBack != null) {
                Row(
                    Modifier
                        .padding(top = 4.dp)
                        .heightIn(min = Sf.minTouch)
                        .clip(Sf.buttonShape)
                        .clickable(role = Role.Button, onClick = onBack)
                        .padding(end = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.AutoMirrored.Outlined.KeyboardArrowLeft, contentDescription = null, tint = Sf.colors.ink)
                    Text(backLabel ?: "", style = MaterialTheme.typography.bodyLarge, color = Sf.colors.ink)
                }
            } else {
                Spacer(Modifier.height(24.dp))
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    if (eyebrow != null) {
                        Text(eyebrow, style = Sf.label, color = Sf.colors.secondary)
                        Spacer(Modifier.height(4.dp))
                    }
                    // 2.7.0: a little smaller on narrow phones (< 360 dp), so long titles do not wrap.
                    val size = if (androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp < 360) titleSize * 0.82f else titleSize.toFloat()
                    Text(
                        title,
                        style = MaterialTheme.typography.displaySmall.copy(fontSize = size.sp, lineHeight = (size * 1.08f).sp, letterSpacing = (-size * 0.015f).sp),
                        color = Sf.colors.ink,
                        modifier = Modifier.semantics { heading() }
                    )
                }
                trailing?.invoke()
            }
            if (subtitle != null) {
                Spacer(Modifier.height(12.dp))
                Text(subtitle, style = MaterialTheme.typography.bodyLarge.copy(fontFamily = com.childsafety.engine.ui.theme.SfMono, fontSize = 13.sp, lineHeight = 21.sp), color = Sf.colors.secondary)
            }
            Spacer(Modifier.height(headerGap))
            content()
        }
    }
}

/**
 * Section label in burner's style: "• Jelzések", mono, with a small dot. [large] keeps the same
 * label but a little brighter (it was a big title in 1.x).
 */
@Composable
fun SectionHeader(text: String, modifier: Modifier = Modifier, large: Boolean = false, trailing: (@Composable () -> Unit)? = null) {
    Row(
        modifier
            .fillMaxWidth()
            .padding(start = 4.dp, end = 4.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(Modifier.size(5.dp).clip(CircleShape).background(if (large) SfPalette.Primary else SfPalette.Ink))
        Spacer(Modifier.width(8.dp))
        Text(
            text,
            style = Sf.label,
            color = SfPalette.Ink,
            modifier = Modifier
                .weight(1f)
                .semantics { heading() }
        )
        trailing?.invoke()
    }
}

/**
 * A burner card: a glass frame (radius 28, 8 dp padding) around a night-navy card, or around a
 * paper card when [paper] is true (brown ink, for lists like the signals).
 */
@Composable
fun SurfaceCard(
    modifier: Modifier = Modifier,
    shape: androidx.compose.ui.graphics.Shape = Sf.cardShape,
    raised: Boolean = false,
    paper: Boolean = false,
    padding: PaddingValues = PaddingValues(20.dp),
    content: @Composable ColumnScope.() -> Unit
) {
    Box(modifier.fillMaxWidth().frame().padding(8.dp)) {
        CompositionLocalProvider(LocalSf provides if (paper) PaperColors else com.childsafety.engine.ui.theme.NightColors) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .then(if (paper) Modifier.paper(shape) else Modifier.surface(shape, raised))
                    .padding(padding),
                content = content
            )
        }
    }
}

/** Grouped list in a frame: label above, rows on one card, footer below. */
@Composable
fun InsetGroup(
    modifier: Modifier = Modifier,
    header: String? = null,
    footer: String? = null,
    paper: Boolean = false,
    content: @Composable ColumnScope.() -> Unit
) {
    Column(modifier.fillMaxWidth()) {
        if (header != null) SectionHeader(header)
        Box(Modifier.fillMaxWidth().frame().padding(8.dp)) {
            CompositionLocalProvider(LocalSf provides if (paper) PaperColors else com.childsafety.engine.ui.theme.NightColors) {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .then(if (paper) Modifier.paper(Sf.groupShape) else Modifier.surface(Sf.groupShape)),
                    content = content
                )
            }
        }
        if (footer != null) {
            Text(
                footer,
                style = MaterialTheme.typography.bodySmall,
                color = Sf.colors.muted,
                modifier = Modifier.padding(start = 8.dp, end = 8.dp, top = 8.dp)
            )
        }
        Spacer(Modifier.height(Sf.groupGap))
    }
}

@Composable
fun RowDivider(inset: Boolean = true) {
    HorizontalDivider(
        modifier = Modifier.padding(start = if (inset) 64.dp else Sf.rowPadding),
        thickness = 1.dp,
        color = Sf.colors.separator
    )
}

/**
 * Icon well: the glyph in a text colour on the raised surface (32 dp, r10). [tint] colours the
 * glyph only, and only for meaning (attention, the lamp, an error); the well always stays neutral.
 */
@Composable
fun IconTile(
    icon: ImageVector,
    tint: Color = Sf.colors.secondary,
    size: Dp = 32.dp,
    shape: androidx.compose.ui.graphics.Shape = Sf.iconTileShape,
    iconSize: Dp = 18.dp
) {
    Box(
        Modifier
            .size(size)
            .clip(shape)
            .background(Sf.colors.raised),
        contentAlignment = Alignment.Center
    ) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(iconSize))
    }
}

@Composable
fun GroupRow(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    icon: ImageVector? = null,
    iconTint: Color? = null,
    value: String? = null,
    showChevron: Boolean = false,
    titleColor: Color = SfPalette.Ink,
    onClick: (() -> Unit)? = null,
    /** Replaces the icon well, e.g. with [PlateMark]. */
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null
) {
    Row(
        modifier
            .fillMaxWidth()
            .heightIn(min = Sf.rowHeight)
            .then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier)
            .padding(horizontal = Sf.rowPadding, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (leading != null) {
            leading()
            Spacer(Modifier.width(16.dp))
        } else if (icon != null) {
            IconTile(icon, tint = iconTint ?: Sf.colors.secondary)
            Spacer(Modifier.width(16.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium, color = if (titleColor == SfPalette.Ink) Sf.colors.ink else titleColor)
            if (subtitle != null) {
                Spacer(Modifier.height(2.dp))
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = Sf.colors.secondary)
            }
        }
        if (value != null) {
            Text(
                value,
                style = MaterialTheme.typography.bodyLarge,
                color = Sf.colors.secondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(start = 8.dp)
            )
        }
        trailing?.invoke()
        if (showChevron) {
            Icon(
                SfIcons.Chevron,
                contentDescription = null,
                tint = Sf.colors.muted,
                modifier = Modifier
                    .padding(start = 8.dp)
                    .size(18.dp)
                    .mirrorInRtl()
            )
        }
    }
}

@Composable
fun ToggleRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    subtitle: String? = null,
    icon: ImageVector? = null,
    enabled: Boolean = true
) {
    val haptics = rememberHaptics()
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = Sf.rowHeight)
            .clickable(enabled = enabled, role = Role.Switch) {
                if (checked) haptics.tick() else haptics.confirm()
                onCheckedChange(!checked)
            }
            .padding(horizontal = Sf.rowPadding, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (icon != null) {
            IconTile(icon)
            Spacer(Modifier.width(16.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium, color = Sf.colors.ink)
            if (subtitle != null) {
                Spacer(Modifier.height(2.dp))
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = Sf.colors.secondary)
            }
        }
        Spacer(Modifier.width(12.dp))
        Switch(
            checked = checked,
            onCheckedChange = null, // the whole row is the touch target
            enabled = enabled,
            colors = SwitchDefaults.colors(
                checkedTrackColor = SfPalette.Primary,
                checkedThumbColor = Color.White,
                checkedBorderColor = Color.Transparent,
                uncheckedTrackColor = SfPalette.Raised,
                uncheckedBorderColor = SfPalette.Line2,
                uncheckedThumbColor = SfPalette.Ink2
            )
        )
    }
}

/** The one primary action of a screen: a white pill with navy text (burner `.btn.wide`). */
@Composable
fun PrimaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    icon: ImageVector? = null,
    height: Dp = 52.dp
) {
    val haptics = rememberHaptics()
    Row(
        modifier
            .fillMaxWidth()
            .heightIn(min = height)
            .alpha(if (enabled) 1f else 0.4f)
            .clip(Sf.buttonShape)
            .background(SfPalette.Button)
            .clickable(enabled = enabled, role = Role.Button) { haptics.tap(); onClick() }
            .padding(horizontal = 20.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (icon != null) {
            Icon(icon, contentDescription = null, tint = SfPalette.OnButton, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
        }
        Text(text, style = MaterialTheme.typography.labelLarge, color = SfPalette.OnButton, textAlign = TextAlign.Center)
    }
}

/** Pill button: white fill ("Mehet"), or white 6 % with a hairline ring ("Most nem"). */
@Composable
fun CapsuleButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    filled: Boolean = false,
    icon: ImageVector? = null,
    height: Dp = 44.dp
) {
    val onPaper = !Sf.colors.isDark
    val fg = when {
        filled && onPaper -> Color.White
        filled -> SfPalette.OnButton
        else -> Sf.colors.ink
    }
    val haptics = rememberHaptics()
    Row(
        modifier
            .heightIn(min = height)
            .clip(Sf.buttonShape)
            .then(
                when {
                    filled && onPaper -> Modifier.background(SfPalette.PaperInk)
                    filled -> Modifier.background(SfPalette.Button)
                    else -> Modifier.background(Sf.colors.raised).border(1.dp, if (onPaper) Color(0x2921140C) else SfPalette.Line2, Sf.buttonShape)
                }
            )
            .clickable(role = Role.Button) { haptics.tap(); onClick() }
            .padding(horizontal = 18.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (icon != null) {
            Icon(icon, contentDescription = null, tint = fg, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
        }
        Text(text, style = MaterialTheme.typography.labelLarge, color = fg)
    }
}

@Composable
fun SecondaryButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, color: Color = Sf.colors.ink, icon: ImageVector? = null) {
    SecondaryButtonFrame(onClick, modifier) { SecondaryLabel(text, icon, color) }
}

/** How long [CopyButton] shows its check before it turns back. */
private const val COPIED_MS = 1_500L

/**
 * A [SecondaryButton] that copies. When [onCopy] reports success the copy glyph and [text] morph
 * into a check and [copiedText] for ~1.5 s, then back (one shot, see [morphTransform]). The
 * confirmation is a polite live region, so TalkBack hears [copiedText] without a Toast.
 */
@Composable
fun CopyButton(
    text: String,
    copiedText: String,
    onCopy: () -> Boolean,
    modifier: Modifier = Modifier,
    color: Color = Sf.colors.ink
) {
    val reduceMotion = rememberReduceMotion()
    var copies by remember { mutableIntStateOf(0) }
    var copied by remember { mutableStateOf(false) }
    // Every successful copy restarts the 1.5 s; nothing runs before the first tap.
    LaunchedEffect(copies) {
        if (copies == 0) return@LaunchedEffect
        copied = true
        delay(COPIED_MS)
        copied = false
    }
    SecondaryButtonFrame(
        onClick = { if (onCopy()) copies++ },
        modifier = modifier.semantics {
            if (copied) {
                contentDescription = copiedText
                liveRegion = LiveRegionMode.Polite
            }
        }
    ) {
        AnimatedContent(
            targetState = copied,
            transitionSpec = { morphTransform(reduceMotion) },
            contentAlignment = Alignment.Center,
            label = "copyButton"
        ) { done ->
            if (done) SecondaryLabel(copiedText, SfIcons.Check, color)
            else SecondaryLabel(text, Icons.Outlined.ContentCopy, color)
        }
    }
}

@Composable
private fun SecondaryButtonFrame(onClick: () -> Unit, modifier: Modifier, content: @Composable BoxScope.() -> Unit) {
    val haptics = rememberHaptics()
    Box(
        modifier
            .fillMaxWidth()
            .heightIn(min = Sf.minTouch)
            .clip(Sf.buttonShape)
            .clickable(role = Role.Button) { haptics.tick(); onClick() },
        contentAlignment = Alignment.Center,
        content = content
    )
}

@Composable
private fun SecondaryLabel(text: String, icon: ImageVector?, color: Color) {
    if (icon == null) {
        Text(text, style = MaterialTheme.typography.labelLarge, color = color, textAlign = TextAlign.Center)
        return
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, contentDescription = null, tint = color, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(6.dp))
        Text(text, style = MaterialTheme.typography.labelLarge, color = color, textAlign = TextAlign.Center)
    }
}

/** Choice chip: pill with a hairline ring; selected = white pill with navy text. */
@Composable
fun GlassChip(
    text: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null
) {
    val haptics = rememberHaptics()
    val fg = if (selected) SfPalette.OnButton else SfPalette.Ink
    Row(
        modifier
            .heightIn(min = 36.dp)
            .clip(Sf.chipShape)
            .then(
                if (selected) Modifier.background(SfPalette.Button)
                else Modifier.background(SfPalette.Raised).border(1.dp, SfPalette.Line2, Sf.chipShape)
            )
            .clickable(role = Role.Checkbox) { haptics.tick(); onClick() }
            .semantics { this.selected = selected }
            .padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        val leading = if (selected) SfIcons.Check16 else icon
        if (leading != null) {
            Icon(leading, contentDescription = null, tint = fg, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(6.dp))
        }
        Text(text, style = MaterialTheme.typography.labelMedium.copy(fontSize = 13.sp), color = fg)
    }
}

/** Quiet fact inside a card ("Keret: 2 óra"): mono on a raised pill, not interactive. */
@Composable
fun InfoChip(text: String, icon: ImageVector, modifier: Modifier = Modifier) {
    Row(
        modifier
            .heightIn(min = 30.dp)
            .clip(Sf.chipShape)
            .background(Sf.colors.raised)
            .padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, contentDescription = null, tint = Sf.colors.secondary, modifier = Modifier.size(14.dp))
        Spacer(Modifier.width(6.dp))
        Text(text, style = MaterialTheme.typography.labelMedium, color = Sf.colors.ink)
    }
}

/**
 * The day ring, the parent's and the child's one rich moment: a dial of 48 quarter-hour ticks,
 * a hairline track and the used time as a lamp arc from 12 o'clock with a round end. Over the
 * limit the arc turns red. [progress] is used / limit.
 */
@Composable
fun TimeRing(
    progress: Float,
    size: Dp,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    val over = progress >= 1f
    val p = progress.coerceIn(0f, 1f)
    // 2.7.0: amber in the last tenth, so "almost over" is seen before it is red.
    val arcColor = when {
        over -> SfPalette.Negative
        p >= WARN_AT -> SfPalette.Attention
        else -> SfPalette.Primary
    }
    Box(modifier.size(size), contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(size)) {
            val d = this.size.minDimension
            val stroke = d * 0.055f
            val tickOuter = d / 2
            val tickZone = d * 0.05f
            val ringRadius = tickOuter - tickZone - stroke
            val c = center
            // Dial: 48 ticks, every 4th (hours of a 12-hour face) a little longer and brighter.
            for (i in 0 until 48) {
                val major = i % 4 == 0
                val a = Math.toRadians(i * 7.5 - 90.0)
                val len = if (major) tickZone else tickZone * 0.55f
                val cos = kotlin.math.cos(a).toFloat()
                val sin = kotlin.math.sin(a).toFloat()
                drawLine(
                    color = Color.White.copy(alpha = if (major) 0.40f else 0.16f),
                    start = Offset(c.x + cos * (tickOuter - len), c.y + sin * (tickOuter - len)),
                    end = Offset(c.x + cos * tickOuter, c.y + sin * tickOuter),
                    strokeWidth = d * 0.008f,
                    cap = StrokeCap.Round
                )
            }
            val topLeft = Offset(c.x - ringRadius, c.y - ringRadius)
            val arcSize = Size(ringRadius * 2, ringRadius * 2)
            drawArc(Color.White.copy(alpha = 0.10f), 0f, 360f, false, topLeft, arcSize, style = Stroke(stroke))
            if (p > 0f) {
                drawArc(arcColor, -90f, 360f * p, false, topLeft, arcSize, style = Stroke(stroke, cap = StrokeCap.Round))
            }
        }
        content()
    }
}

/** Quick action ("+15 perc"): a small frame with a glass well; active = coral icon. */
@Composable
fun QuickTile(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    active: Boolean = false
) {
    val haptics = rememberHaptics()
    Column(
        modifier
            .frame(Sf.tileShape)
            .clickable(role = Role.Button) { haptics.confirm(); onClick() }
            .semantics { if (active) stateDescription = "●" }
            .padding(vertical = 16.dp, horizontal = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        val reduceMotion = rememberReduceMotion()
        Box(
            Modifier.size(44.dp).clip(CircleShape).background(if (active) SfPalette.Primary else SfPalette.Card),
            contentAlignment = Alignment.Center
        ) {
            // Pause ↔ play, moon ↔ sun: the glyph morphs once when it changes, never on first show.
            AnimatedContent(
                targetState = icon,
                transitionSpec = { morphTransform(reduceMotion) },
                contentAlignment = Alignment.Center,
                label = "quickTileIcon"
            ) { glyph ->
                Icon(glyph, contentDescription = null, tint = if (active) SfPalette.OnPrimary else SfPalette.Ink, modifier = Modifier.size(20.dp))
            }
        }
        Text(
            label,
            style = Sf.label.copy(fontSize = 12.sp),
            color = SfPalette.Ink,
            textAlign = TextAlign.Center,
            maxLines = 2
        )
    }
}

/** A stat in burner's style: a serif figure over a mono label. */
@Composable
fun StatTile(label: String, value: String, modifier: Modifier = Modifier) {
    Column(
        modifier
            .surface(Sf.cardShape, raised = true)
            .padding(horizontal = 16.dp, vertical = 12.dp)
            .semantics(mergeDescendants = true) {}
    ) {
        Text(value, style = MaterialTheme.typography.headlineSmall, color = Sf.colors.ink)
        Spacer(Modifier.height(2.dp))
        Text(label, style = MaterialTheme.typography.labelMedium, color = Sf.colors.secondary)
    }
}

/** The child's initial on the raised surface (44 dp, r12). */
@Composable
fun Avatar(initial: String, modifier: Modifier = Modifier) {
    Box(
        modifier
            .size(44.dp)
            .clip(CircleShape)
            .background(SfPalette.Raised)
            .border(1.dp, SfPalette.Line2, CircleShape),
        contentAlignment = Alignment.Center
    ) {
        Text(initial, style = MaterialTheme.typography.headlineSmall.copy(fontSize = 22.sp, lineHeight = 24.sp), color = Sf.colors.ink)
    }
}

/**
 * The signature: the opaque black plate the screen protection puts over content, drawn small
 * wherever SafeFrame talks about covering something (signals, the protection card).
 */
@Composable
fun PlateMark(size: Dp = 32.dp, modifier: Modifier = Modifier) {
    Box(
        modifier
            .size(size)
            .clip(Sf.iconTileShape)
            .background(Sf.colors.raised),
        contentAlignment = Alignment.Center
    ) {
        Box(
            Modifier
                .size(width = size * 0.56f, height = size * 0.40f)
                .clip(RoundedCornerShape(3.dp))
                .background(SfPalette.Plate)
                .border(1.dp, SfPalette.Ink.copy(alpha = 0.22f), RoundedCornerShape(3.dp))
        )
    }
}

/** Status is shown with a dot + words, never colour alone. */
@Composable
fun severityColor(severity: Severity): Color = when (severity) {
    Severity.HIGH -> Sf.colors.serious
    Severity.MEDIUM -> Sf.colors.attention
    Severity.LOW -> Sf.colors.ok
}

@Composable
fun StatusDot(color: Color, modifier: Modifier = Modifier) {
    Box(
        modifier
            .size(8.dp)
            .clip(CircleShape)
            .background(color)
    )
}

@Composable
fun EmptyState(icon: ImageVector, title: String, body: String, modifier: Modifier = Modifier) {
    Column(
        modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp, vertical = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Icon(icon, contentDescription = null, tint = Sf.colors.muted, modifier = Modifier.size(24.dp))
        Text(title, style = MaterialTheme.typography.titleMedium, color = Sf.colors.ink, textAlign = TextAlign.Center)
        Text(body, style = MaterialTheme.typography.bodyMedium, color = Sf.colors.secondary, textAlign = TextAlign.Center)
    }
}

/** A card for a key number with an optional progress bar. */
@Composable
fun SummaryCard(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    detail: String? = null,
    progress: Float? = null,
    stateText: String? = null
) {
    SurfaceCard(
        modifier.semantics(mergeDescendants = true) { if (stateText != null) stateDescription = stateText }
    ) {
        Text(label, style = MaterialTheme.typography.bodyMedium, color = Sf.colors.secondary)
        Spacer(Modifier.height(4.dp))
        Text(value, style = MaterialTheme.typography.headlineSmall, color = Sf.colors.ink)
        if (progress != null) {
            Spacer(Modifier.height(12.dp))
            ProgressBar(progress)
        }
        if (detail != null) {
            Spacer(Modifier.height(8.dp))
            Text(detail, style = MaterialTheme.typography.bodyMedium, color = Sf.colors.secondary)
        }
    }
}

/** Share of the limit from which rings and bars turn amber (2.7.0). */
const val WARN_AT = 0.9f

/** Lamp bar on the raised track; amber near the limit, red at it. */
@Composable
fun ProgressBar(progress: Float, modifier: Modifier = Modifier, height: Dp = 6.dp) {
    val p = progress.coerceIn(0f, 1f)
    val color = when {
        p >= 1f -> SfPalette.Negative
        p >= WARN_AT -> SfPalette.Attention
        else -> SfPalette.Primary
    }
    Box(
        modifier
            .fillMaxWidth()
            .height(height)
            .clip(CircleShape)
            .background(Sf.colors.raised)
    ) {
        Box(
            Modifier
                .fillMaxWidth(p)
                .height(height)
                .clip(CircleShape)
                .background(color)
        )
    }
}

/** Bottom area for a screen's single primary action (onboarding, PIN). */
@Composable
fun BottomActions(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = Sf.gutter, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
        content = content
    )
}

/** Item for [TabBar]; [badge] puts a coral dot on the icon (2.7.0: new signals). */
data class TabItem(val label: String, val icon: ImageVector, val badge: Boolean = false, val badgeDescription: String? = null)

/**
 * 2.7.0: the week as seven bars, oldest first, today last and in the accent colour. A day over
 * its limit is red; [limits] holds each day's limit (0 = none). Day names in mono under the bars.
 */
@Composable
fun WeekBars(week: List<Int>, limits: List<Int>, dayLabels: List<String>, description: String, modifier: Modifier = Modifier) {
    if (week.isEmpty()) return
    val top = maxOf(week.max(), limits.maxOrNull() ?: 0, 60).toFloat()
    Column(modifier.fillMaxWidth().semantics(mergeDescendants = true) { contentDescription = description }) {
        Canvas(Modifier.fillMaxWidth().height(96.dp)) {
            val n = week.size
            val slot = size.width / n
            val barW = slot * 0.46f
            for (i in 0 until n) {
                val limit = limits.getOrElse(i) { 0 }
                val h = (week[i] / top).coerceIn(0f, 1f) * size.height
                val color = when {
                    limit > 0 && week[i] > limit -> SfPalette.Negative
                    i == n - 1 -> SfPalette.Primary
                    else -> SfPalette.Ink2.copy(alpha = 0.45f)
                }
                val x = slot * i + (slot - barW) / 2
                // The track shows the whole column; the limit as a hairline tick.
                drawRoundRect(Color.White.copy(alpha = 0.06f), Offset(x, 0f), Size(barW, size.height), androidx.compose.ui.geometry.CornerRadius(barW / 2))
                if (h > 0f) drawRoundRect(color, Offset(x, size.height - h), Size(barW, h), androidx.compose.ui.geometry.CornerRadius(barW / 2))
                if (limit > 0) {
                    val y = size.height - (limit / top).coerceIn(0f, 1f) * size.height
                    drawLine(Color.White.copy(alpha = 0.35f), Offset(x - 3f, y), Offset(x + barW + 3f, y), strokeWidth = 2f)
                }
            }
        }
        Spacer(Modifier.height(6.dp))
        Row(Modifier.fillMaxWidth()) {
            dayLabels.forEachIndexed { i, d ->
                Text(
                    d,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (i == dayLabels.lastIndex) Sf.colors.ink else Sf.colors.muted,
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }
}

/** 2.7.0: a small coral "ÚJ" pill next to something the parent has not seen yet. */
@Composable
fun NewPill(text: String, modifier: Modifier = Modifier) {
    Box(
        modifier
            .clip(Sf.chipShape)
            .background(SfPalette.Primary)
            .padding(horizontal = 8.dp, vertical = 2.dp)
    ) {
        Text(text, style = MaterialTheme.typography.labelSmall, color = SfPalette.OnPrimary)
    }
}

/**
 * Tab bar as burner's pill nav: a floating pill (white hairline ring on night navy), the selected
 * tab a white pill with icon and label, the others icon only (their labels are for TalkBack).
 */
@Composable
fun TabBar(items: List<TabItem>, selected: Int, onSelect: (Int) -> Unit, modifier: Modifier = Modifier) {
    Box(
        modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        contentAlignment = Alignment.Center
    ) {
        Row(
            Modifier
                .clip(RoundedCornerShape(32.dp))
                .background(SfPalette.Deep.copy(alpha = 0.92f))
                .border(1.dp, Color.White.copy(alpha = 0.28f), RoundedCornerShape(32.dp))
                .padding(6.dp),
            horizontalArrangement = Arrangement.spacedBy(2.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            items.forEachIndexed { i, item -> TabCell(item, i == selected) { onSelect(i) } }
        }
    }
}

@Composable
private fun RowScope.TabCell(item: TabItem, selected: Boolean, onClick: () -> Unit) {
    val haptics = rememberHaptics()
    Row(
        Modifier
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(24.dp))
            .then(if (selected) Modifier.background(SfPalette.Button) else Modifier)
            .clickable(role = Role.Tab) { if (!selected) haptics.tick(); onClick() }
            .semantics {
                this.selected = selected
                contentDescription = listOfNotNull(item.label, item.badgeDescription.takeIf { item.badge }).joinToString(", ")
            }
            .padding(horizontal = if (selected) 18.dp else 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box {
            Icon(item.icon, contentDescription = null, tint = if (selected) SfPalette.OnButton else Color.White.copy(alpha = 0.78f), modifier = Modifier.size(20.dp))
            if (item.badge) {
                Box(
                    Modifier
                        .align(Alignment.TopEnd)
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(SfPalette.Primary)
                        .border(1.dp, SfPalette.Deep, CircleShape)
                )
            }
        }
        if (selected) {
            Spacer(Modifier.width(8.dp))
            Text(item.label, style = Sf.label, color = SfPalette.OnButton, maxLines = 1)
        }
    }
}

/** Mirrors a directional icon (chevron) in right-to-left layouts. */
@Composable
private fun Modifier.mirrorInRtl(): Modifier =
    if (androidx.compose.ui.platform.LocalLayoutDirection.current == androidx.compose.ui.unit.LayoutDirection.Rtl)
        this.then(Modifier.graphicsLayer { scaleX = -1f }) else this
