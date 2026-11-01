package com.childsafety.engine.ui.components

import com.childsafety.engine.ui.rememberHaptics
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.childsafety.engine.family.Severity
import com.childsafety.engine.ui.theme.Sf
import com.childsafety.engine.ui.theme.SfBrush
import com.childsafety.engine.ui.theme.SfIcons
import com.childsafety.engine.ui.theme.SfPalette
import com.childsafety.engine.ui.theme.glass

/** Room the floating toolbar needs at the bottom of a scrolling page. */
val FloatingBarClearance = 120.dp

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
    titleSize: Int = 40,
    /** Space between the header and the first item (Figma: 14 parent, 18 child). */
    headerGap: Dp = 14.dp,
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
                Spacer(Modifier.height(16.dp))
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    if (eyebrow != null) {
                        Text(eyebrow, style = MaterialTheme.typography.bodyMedium.copy(fontSize = 14.sp, lineHeight = 17.sp, fontWeight = FontWeight.Medium), color = Sf.colors.secondary)
                        Spacer(Modifier.height(2.dp))
                    }
                    Text(
                        title,
                        style = MaterialTheme.typography.displaySmall.copy(fontSize = titleSize.sp, lineHeight = (titleSize * 1.17f).sp, letterSpacing = (-titleSize * 0.015f).sp),
                        color = Sf.colors.ink,
                        modifier = Modifier.semantics { heading() }
                    )
                }
                trailing?.invoke()
            }
            if (subtitle != null) {
                Spacer(Modifier.height(4.dp))
                Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = Sf.colors.secondary)
            }
            Spacer(Modifier.height(headerGap))
            content()
        }
    }
}

/** Section title ("Jelzések") with an optional trailing action ("Összes"). */
@Composable
fun SectionHeader(text: String, modifier: Modifier = Modifier, large: Boolean = false, trailing: (@Composable () -> Unit)? = null) {
    Row(
        modifier
            .fillMaxWidth()
            .padding(start = if (large) 0.dp else 4.dp, bottom = if (large) 14.dp else 8.dp, top = if (large) 0.dp else 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text,
            style = if (large) MaterialTheme.typography.headlineSmall.copy(fontSize = 22.sp, lineHeight = 26.sp)
            else MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
            color = if (large) Sf.colors.ink else Sf.colors.secondary,
            modifier = Modifier
                .weight(1f)
                .semantics { heading() }
        )
        trailing?.invoke()
    }
}

/** Glass card (radius 32 by default) with the gradient hairline. */
@Composable
fun GlassCard(
    modifier: Modifier = Modifier,
    shape: androidx.compose.ui.graphics.Shape = Sf.cardShape,
    fillAlpha: Float = 0.12f,
    tint: Brush? = null,
    padding: PaddingValues = PaddingValues(16.dp),
    content: @Composable ColumnScope.() -> Unit
) {
    Column(
        modifier
            .fillMaxWidth()
            .glass(shape, fillAlpha, tint)
            .padding(padding),
        content = content
    )
}

/** Grouped list on glass (radius 28): rows separated by hairlines. */
@Composable
fun InsetGroup(
    modifier: Modifier = Modifier,
    header: String? = null,
    footer: String? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    Column(modifier.fillMaxWidth()) {
        if (header != null) SectionHeader(header)
        Column(
            Modifier
                .fillMaxWidth()
                .glass(Sf.groupShape, fillAlpha = 0.10f),
            content = content
        )
        if (footer != null) {
            Text(
                footer,
                style = MaterialTheme.typography.bodySmall,
                color = Sf.colors.secondary,
                modifier = Modifier.padding(start = 4.dp, end = 4.dp, top = 8.dp)
            )
        }
        Spacer(Modifier.height(Sf.groupGap + 8.dp))
    }
}

@Composable
fun RowDivider(inset: Boolean = true) {
    HorizontalDivider(
        modifier = Modifier.padding(start = if (inset) 72.dp else Sf.rowPadding, end = Sf.rowPadding),
        thickness = 1.dp,
        color = Sf.colors.separator
    )
}

/** Rounded icon tile: the glyph in the semantic colour on a 22 % wash of it (Figma 40 dp, r14). */
@Composable
fun IconTile(
    icon: ImageVector,
    tint: Color = Sf.colors.ink,
    background: Color = tint.copy(alpha = 0.22f),
    size: Dp = 40.dp,
    shape: androidx.compose.ui.graphics.Shape = Sf.iconTileShape,
    iconSize: Dp = 20.dp
) {
    Box(
        Modifier
            .size(size)
            .clip(shape)
            .background(background),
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
    titleColor: Color = Sf.colors.ink,
    onClick: (() -> Unit)? = null,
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
        if (icon != null) {
            IconTile(icon, tint = iconTint ?: Sf.colors.ink, background = (iconTint ?: Color.White).copy(alpha = if (iconTint == null) 0.14f else 0.22f))
            Spacer(Modifier.width(14.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge.copy(fontSize = 16.sp, lineHeight = 19.sp, fontWeight = FontWeight.Medium), color = titleColor)
            if (subtitle != null) {
                Spacer(Modifier.height(2.dp))
                Text(subtitle, style = MaterialTheme.typography.bodyMedium.copy(fontSize = 14.sp, lineHeight = 17.sp), color = Sf.colors.secondary)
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
                tint = Sf.colors.ink,
                modifier = Modifier
                    .padding(start = 14.dp)
                    .size(20.dp)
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
            IconTile(icon, background = Color.White.copy(alpha = 0.14f))
            Spacer(Modifier.width(14.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge.copy(fontSize = 16.sp, lineHeight = 19.sp, fontWeight = FontWeight.Medium), color = Sf.colors.ink)
            if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodyMedium.copy(fontSize = 14.sp, lineHeight = 17.sp), color = Sf.colors.secondary)
        }
        Switch(
            checked = checked,
            onCheckedChange = null, // the whole row is the touch target
            enabled = enabled,
            colors = SwitchDefaults.colors(
                checkedTrackColor = SfPalette.Mint,
                checkedThumbColor = Color.White,
                checkedBorderColor = Color.Transparent,
                uncheckedTrackColor = Color.White.copy(alpha = 0.14f),
                uncheckedBorderColor = Color.White.copy(alpha = 0.35f),
                uncheckedThumbColor = Color.White.copy(alpha = 0.8f)
            )
        )
    }
}

/** Blue→violet capsule: the one primary action of a screen. */
@Composable
fun PrimaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    icon: ImageVector? = null,
    height: Dp = 60.dp
) {
    val haptics = rememberHaptics()
    Row(
        modifier
            .fillMaxWidth()
            .heightIn(min = height)
            .alpha(if (enabled) 1f else 0.45f)
            .clip(Sf.buttonShape)
            .background(SfBrush.Primary)
            .clickable(enabled = enabled, role = Role.Button) { haptics.tap(); onClick() }
            .padding(horizontal = 24.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (icon != null) {
            Icon(icon, contentDescription = null, tint = Color.White, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(8.dp))
        }
        Text(text, style = MaterialTheme.typography.labelLarge.copy(fontSize = 16.sp, lineHeight = 19.sp, fontWeight = FontWeight.Medium), color = Color.White, textAlign = TextAlign.Center)
    }
}

/** Secondary capsule: outlined glass ("Most nem") or solid white ("Mehet"). */
@Composable
fun CapsuleButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    filled: Boolean = false,
    icon: ImageVector? = null,
    height: Dp = 48.dp
) {
    val fg = if (filled) Sf.onWhite else Color.White
    val haptics = rememberHaptics()
    Row(
        modifier
            .heightIn(min = height)
            .clip(Sf.buttonShape)
            .then(
                if (filled) Modifier.background(Color.White)
                else Modifier.border(1.dp, Color.White.copy(alpha = 0.40f), Sf.buttonShape)
            )
            .clickable(role = Role.Button) { haptics.tap(); onClick() }
            .padding(horizontal = 24.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (icon != null) {
            Icon(icon, contentDescription = null, tint = fg, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(8.dp))
        }
        Text(text, style = MaterialTheme.typography.labelLarge.copy(fontSize = 16.sp, lineHeight = 19.sp, fontWeight = FontWeight.Medium), color = fg)
    }
}

@Composable
fun SecondaryButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, color: Color = Sf.colors.ink) {
    val haptics = rememberHaptics()
    Box(
        modifier
            .fillMaxWidth()
            .heightIn(min = Sf.minTouch)
            .clip(Sf.buttonShape)
            .clickable(role = Role.Button) { haptics.tick(); onClick() },
        contentAlignment = Alignment.Center
    ) {
        Text(text, style = MaterialTheme.typography.bodyLarge, color = color, textAlign = TextAlign.Center)
    }
}

/** Filter chip from Figma: 36 dp, r12, white 35 % outline; selected = gradient fill + check. */
@Composable
fun GlassChip(
    text: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    iconTint: Color = Color.White
) {
    val haptics = rememberHaptics()
    Row(
        modifier
            .heightIn(min = 34.dp)
            .clip(Sf.chipShape)
            .then(
                if (selected) Modifier.background(SfBrush.Primary)
                else Modifier.border(1.dp, Color.White.copy(alpha = 0.35f), Sf.chipShape)
            )
            .clickable(role = Role.Checkbox) { haptics.tick(); onClick() }
            .semantics { this.selected = selected }
            .padding(horizontal = 14.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        val leading = if (selected) SfIcons.Check16 else icon
        if (leading != null) {
            Icon(leading, contentDescription = null, tint = if (selected) Color.White else iconTint, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(6.dp))
        }
        Text(text, style = MaterialTheme.typography.bodyLarge.copy(fontSize = 14.sp, lineHeight = 16.sp, fontWeight = FontWeight.Medium), color = Color.White)
    }
}

/** Info chip inside a card ("⌛ Keret: 2 óra"): outline only, not interactive. */
@Composable
fun InfoChip(text: String, icon: ImageVector, iconTint: Color, modifier: Modifier = Modifier) {
    Row(
        modifier
            .heightIn(min = 34.dp)
            .border(1.dp, Color.White.copy(alpha = 0.35f), Sf.chipShape)
            .padding(horizontal = 14.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, contentDescription = null, tint = iconTint, modifier = Modifier.size(16.dp))
        Spacer(Modifier.width(6.dp))
        Text(text, style = MaterialTheme.typography.bodyLarge.copy(fontSize = 14.sp, lineHeight = 16.sp, fontWeight = FontWeight.Medium), color = Color.White)
    }
}

/**
 * The time ring: track white 14 %, used part as a Mint→Blue arc from 12 o'clock clockwise,
 * stroke 9 % of the diameter, butt ends (Figma). [progress] is used / limit.
 */
@Composable
fun TimeRing(
    progress: Float,
    size: Dp,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    val p = progress.coerceIn(0f, 1f)
    Box(modifier.size(size), contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(size)) {
            val stroke = this.size.minDimension * 0.09f
            val inset = stroke / 2
            val arcSize = Size(this.size.width - stroke, this.size.height - stroke)
            val topLeft = Offset(inset, inset)
            drawArc(Color.White.copy(alpha = 0.12f), 0f, 360f, false, topLeft, arcSize, style = Stroke(stroke))
            if (p > 0f) {
                // The gradient runs left (mint) → right (blue) across the ring, as in Figma.
                drawArc(SfBrush.Time, -90f, 360f * p, false, topLeft, arcSize, style = Stroke(stroke, cap = StrokeCap.Butt))
            }
        }
        content()
    }
}

/** Quick-action tile ("+15 perc"): glass r28, a 44 dp tinted icon square, label below. */
@Composable
fun QuickTile(
    icon: ImageVector,
    label: String,
    tint: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    active: Boolean = false
) {
    val haptics = rememberHaptics()
    Column(
        modifier
            .glass(Sf.tileShape, fillAlpha = if (active) 0.22f else 0.12f)
            .clickable(role = Role.Button) { haptics.confirm(); onClick() }
            .semantics { if (active) stateDescription = "●" }
            .padding(vertical = 16.dp, horizontal = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        IconTile(icon, tint = tint, background = tint.copy(alpha = 0.25f), size = 44.dp, shape = RoundedCornerShape(16.dp), iconSize = 22.dp)
        Text(
            label,
            style = MaterialTheme.typography.bodyLarge.copy(fontSize = 14.sp, lineHeight = 16.sp, fontWeight = FontWeight.Medium),
            color = Sf.colors.ink,
            textAlign = TextAlign.Center,
            maxLines = 2
        )
    }
}

/** Small glass stat ("Ma eddig / 1 ó 24 p"), r22. */
@Composable
fun StatTile(label: String, value: String, modifier: Modifier = Modifier) {
    Column(
        modifier
            .glass(RoundedCornerShape(22.dp), fillAlpha = 0.10f)
            .padding(horizontal = 16.dp, vertical = 12.dp)
            .semantics(mergeDescendants = true) {}
    ) {
        Text(label, style = MaterialTheme.typography.bodyMedium.copy(fontSize = 13.sp, lineHeight = 15.sp, fontWeight = FontWeight.Medium), color = Sf.text60)
        Spacer(Modifier.height(2.dp))
        Text(value, style = MaterialTheme.typography.headlineSmall.copy(fontSize = 20.sp, lineHeight = 23.sp), color = Sf.colors.ink)
    }
}

/** Gradient avatar square with the child's initial (48 dp, r16). */
@Composable
fun Avatar(initial: String, modifier: Modifier = Modifier) {
    Box(
        modifier
            .size(48.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(SfBrush.Avatar),
        contentAlignment = Alignment.Center
    ) {
        Text(initial, style = MaterialTheme.typography.headlineSmall.copy(fontSize = 20.sp, lineHeight = 23.sp), color = Color.White)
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
            .size(10.dp)
            .clip(CircleShape)
            .background(color)
    )
}

@Composable
fun EmptyState(icon: ImageVector, title: String, body: String, modifier: Modifier = Modifier) {
    Column(
        modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp, vertical = 28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Icon(icon, contentDescription = null, tint = Sf.colors.secondary, modifier = Modifier.size(32.dp))
        Text(title, style = MaterialTheme.typography.titleMedium, color = Sf.colors.ink, textAlign = TextAlign.Center)
        Text(body, style = MaterialTheme.typography.bodyMedium, color = Sf.colors.secondary, textAlign = TextAlign.Center)
    }
}

/** A glass card for a key number with an optional progress bar. */
@Composable
fun SummaryCard(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    detail: String? = null,
    progress: Float? = null,
    stateText: String? = null
) {
    GlassCard(
        modifier.semantics(mergeDescendants = true) { if (stateText != null) stateDescription = stateText },
        padding = PaddingValues(20.dp)
    ) {
        Text(label, style = MaterialTheme.typography.bodyMedium, color = Sf.colors.secondary)
        Spacer(Modifier.height(2.dp))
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

/** Mint→Blue bar on a white 14 % track; turns Sunset/Rose near and at the limit. */
@Composable
fun ProgressBar(progress: Float, modifier: Modifier = Modifier, height: Dp = 8.dp) {
    val p = progress.coerceIn(0f, 1f)
    val brush: Brush = when {
        p >= 1f -> SolidColor(Sf.colors.serious)
        p >= 0.85f -> SolidColor(Sf.colors.attention)
        else -> SfBrush.Time
    }
    Box(
        modifier
            .fillMaxWidth()
            .height(height)
            .clip(CircleShape)
            .background(Color.White.copy(alpha = 0.14f))
    ) {
        Box(
            Modifier
                .fillMaxWidth(p)
                .height(height)
                .clip(CircleShape)
                .background(brush)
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

/** Toolbar item for [FloatingTabBar]. */
data class TabItem(val label: String, val icon: ImageVector)

/**
 * Material 3 Expressive floating toolbar from Figma: #1C1E2E at 82 % with the hairline, r34,
 * selected item = blue→violet pill with icon + label, others icon only (labels for TalkBack).
 */
@Composable
fun FloatingTabBar(items: List<TabItem>, selected: Int, onSelect: (Int) -> Unit, modifier: Modifier = Modifier) {
    Row(
        modifier
            .shadow(24.dp, RoundedCornerShape(36.dp), ambientColor = Color.Black.copy(alpha = 0.35f), spotColor = Color.Black.copy(alpha = 0.35f))
            .clip(RoundedCornerShape(36.dp))
            .background(SfPalette.Toolbar.copy(alpha = 0.82f))
            .border(1.dp, SfBrush.Hairline, RoundedCornerShape(36.dp))
            .padding(8.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        items.forEachIndexed { i, item -> TabPill(item, i == selected) { onSelect(i) } }
    }
}

@Composable
private fun RowScope.TabPill(item: TabItem, selected: Boolean, onClick: () -> Unit) {
    val haptics = rememberHaptics()
    Row(
        Modifier
            .clip(RoundedCornerShape(28.dp))
            .then(if (selected) Modifier.background(SfBrush.Primary) else Modifier)
            .clickable(role = Role.Tab) { if (!selected) haptics.tick(); onClick() }
            .semantics { this.selected = selected }
            .padding(horizontal = if (selected) 18.dp else 14.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(item.icon, contentDescription = item.label, tint = Color.White, modifier = Modifier.size(22.dp))
        if (selected) {
            Spacer(Modifier.width(8.dp))
            Text(item.label, style = MaterialTheme.typography.bodyLarge.copy(fontSize = 15.sp, lineHeight = 22.sp, fontWeight = FontWeight.Medium), color = Color.White, maxLines = 1)
        }
    }
}

/** Mirrors a directional icon (chevron) in right-to-left layouts. */
@Composable
private fun Modifier.mirrorInRtl(): Modifier =
    if (androidx.compose.ui.platform.LocalLayoutDirection.current == androidx.compose.ui.unit.LayoutDirection.Rtl)
        this.then(Modifier.graphicsLayer { scaleX = -1f }) else this
