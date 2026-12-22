package com.childsafety.engine.ui.components

import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsTopHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowLeft
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.collapse
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.expand
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.childsafety.engine.R
import com.childsafety.engine.family.Severity
import com.childsafety.engine.ui.rememberHaptics
import com.childsafety.engine.ui.theme.LocalBackdrop
import com.childsafety.engine.ui.theme.LocalSf
import com.childsafety.engine.ui.theme.NightColors
import com.childsafety.engine.ui.theme.PaperColors
import com.childsafety.engine.ui.theme.Sf
import com.childsafety.engine.ui.theme.SfIcons
import com.childsafety.engine.ui.theme.SfPalette
import com.childsafety.engine.ui.theme.paper
import com.childsafety.engine.ui.theme.surface
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Locale

/** Room at the end of a scrolling page (the tab bar is docked below the page, not over it). */
val FloatingBarClearance = 28.dp

/** A label in the site's style: upper case in the phone's language. */
@Composable
fun eyebrowText(text: String): String {
    val locale = LocalConfiguration.current.locales[0] ?: Locale.getDefault()
    return text.uppercase(locale)
}

/**
 * A scrolling page (2.16): the site's section opening. An upper-case label ([eyebrow]), the title
 * as a tight Inter headline that rises in word by word, a lede ([subtitle]), then the content,
 * whose blocks rise in one after another ([entrance]). Scrolling moves the header up at a
 * slower pace and fades it, the backdrop's branch shadow drifts with it, and a compact bar with
 * the title fades in at the top. Sub-pages ([onBack]) follow the predictive back gesture: the page
 * shrinks and slides with the finger before it closes.
 */
@Composable
fun Page(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    eyebrow: String? = null,
    titleSize: Int = 38,
    /** Space between the header and the first item. */
    headerGap: Dp = 22.dp,
    trailing: (@Composable () -> Unit)? = null,
    /** Sub-pages show a back pill ("‹ Beállítások") above the title. */
    backLabel: String? = null,
    onBack: (() -> Unit)? = null,
    /**
     * 4.0.0: sub-pages pass false to skip the entrance choreography (headline reveal and the
     * staggered block rise) and show every final state at once, like reduced motion does.
     * Tab roots keep the default true.
     */
    entrance: Boolean = true,
    bottomPadding: PaddingValues = PaddingValues(bottom = FloatingBarClearance),
    content: @Composable ColumnScope.() -> Unit
) {
    val scroll = rememberScrollState()
    val backdrop = LocalBackdrop.current
    LaunchedEffect(scroll) { snapshotFlow { scroll.value }.collect { backdrop.scroll = it.toFloat() } }
    val entranceClock = rememberEntranceClock(title)
    var headerBottom by remember { mutableFloatStateOf(0f) }
    val back = rememberPredictiveBack(onBack)

    Box(modifier.fillMaxSize().then(back.modifier)) {
        CompositionLocalProvider(LocalEntrance provides if (entrance) entranceClock else EntranceClock.Still) {
            Column(
                Modifier
                    .fillMaxSize()
                    .verticalScroll(scroll)
                    .statusBarsPadding()
                    .padding(bottomPadding)
            ) {
                Column(
                    Modifier
                        .widthIn(max = 640.dp)
                        .align(Alignment.CenterHorizontally)
                        .padding(horizontal = Sf.gutter)
                ) {
                    Column(
                        Modifier
                            .onPlaced { headerBottom = it.positionInParent().y + it.size.height }
                            .graphicsLayer {
                                val s = scroll.value.toFloat()
                                translationY = s * 0.35f
                                alpha = (1f - s / (headerBottom.coerceAtLeast(1f) * 0.9f)).coerceIn(0f, 1f)
                            }
                    ) {
                        if (onBack != null) {
                            BackPill(backLabel, onBack)
                        } else {
                            Spacer(Modifier.height(26.dp))
                        }
                        Row(verticalAlignment = Alignment.Top) {
                            Column(Modifier.weight(1f)) {
                                if (eyebrow != null) {
                                    Text(eyebrowText(eyebrow), style = Sf.eyebrow, color = Sf.colors.secondary, modifier = Modifier.entrance(distance = 10f))
                                    Spacer(Modifier.height(12.dp))
                                }
                                // A little smaller on narrow phones (< 360 dp), so long titles do not wrap.
                                val size = if (LocalConfiguration.current.screenWidthDp < 360) titleSize * 0.84f else titleSize.toFloat()
                                RevealHeadline(
                                    title,
                                    style = MaterialTheme.typography.displaySmall.copy(fontSize = size.sp, lineHeight = (size * 1.06f).sp),
                                    color = Sf.colors.ink,
                                    animate = entrance
                                )
                            }
                            if (trailing != null) {
                                Spacer(Modifier.width(12.dp))
                                Box(Modifier.entrance()) { trailing() }
                            }
                        }
                        if (subtitle != null) {
                            Spacer(Modifier.height(14.dp))
                            Text(subtitle, style = MaterialTheme.typography.bodyLarge, color = Sf.colors.secondary, modifier = Modifier.entrance())
                        }
                    }
                    Spacer(Modifier.height(headerGap))
                    content()
                }
            }
        }
        CompactBar(title, scroll, { headerBottom }, onBack)
    }
}

/** "‹ Beállítások": the way back on a sub-page, a quiet pill. */
@Composable
private fun BackPill(label: String?, onBack: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    Row(
        Modifier
            .padding(top = 6.dp, bottom = 10.dp)
            .heightIn(min = Sf.minTouch)
            .pressScale(interaction)
            .clip(Sf.buttonShape)
            .clickable(interaction, androidx.compose.material.ripple.rememberRipple(), role = Role.Button, onClick = onBack)
            .padding(end = 14.dp, start = 2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(Icons.AutoMirrored.Outlined.KeyboardArrowLeft, contentDescription = null, tint = Sf.colors.ink)
        Text(label ?: "", style = MaterialTheme.typography.titleSmall, color = Sf.colors.ink)
    }
}

/**
 * The compact top bar that fades in once the big title has scrolled away (site `.nav.is-scrolled`):
 * solid night with a hairline. Composed only past the threshold; its alpha is read in the layer.
 */
@Composable
private fun BoxScope.CompactBar(title: String, scroll: ScrollState, headerBottom: () -> Float, onBack: (() -> Unit)?) {
    val show by remember { derivedStateOf { scroll.value > headerBottom() * 0.55f } }
    AnimatedVisibility(
        visible = show,
        enter = fadeIn(tween(220)),
        exit = fadeOut(tween(180)),
        modifier = Modifier.align(Alignment.TopCenter)
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                // Opaque: without a blur behind it, any see-through reads as a smudge.
                .background(Brush.verticalGradient(listOf(SfPalette.Page, SfPalette.Deep)))
        ) {
            Spacer(Modifier.windowInsetsTopHeight(WindowInsets.statusBars))
            Row(
                Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (onBack != null) {
                    val backDesc = stringResource(R.string.a11y_back_button)
                    Box(
                        Modifier.size(48.dp).clip(CircleShape).clickable(role = Role.Button, onClick = onBack)
                            .semantics { contentDescription = backDesc },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(Icons.AutoMirrored.Outlined.KeyboardArrowLeft, contentDescription = null, tint = Sf.colors.ink)
                    }
                } else {
                    Spacer(Modifier.width(12.dp))
                }
                Text(
                    title,
                    style = MaterialTheme.typography.titleMedium.copy(fontFamily = com.childsafety.engine.ui.theme.SfDisplay),
                    color = Sf.colors.ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            HorizontalDivider(thickness = 1.dp, color = SfPalette.Hairline)
        }
    }
}

/** State of a predictive back gesture on a sub-page: 0 at rest, 1 at the commit point. */
private class PredictiveBack(val modifier: Modifier)

@Composable
private fun rememberPredictiveBack(onBack: (() -> Unit)?): PredictiveBack {
    val reduce = rememberReduceMotion()
    val progress = remember { Animatable(0f) }
    val edgeLeft = remember { mutableStateOf(true) }
    val scope = rememberCoroutineScope()
    if (onBack != null) {
        PredictiveBackHandler { events ->
            try {
                events.collect { e ->
                    edgeLeft.value = e.swipeEdge == androidx.activity.BackEventCompat.EDGE_LEFT
                    if (!reduce) progress.snapTo(e.progress)
                }
                onBack()
                progress.snapTo(0f)
            } catch (c: CancellationException) {
                scope.launch { progress.animateTo(0f, spring(stiffness = Spring.StiffnessMediumLow)) }
                throw c
            }
        }
    }
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    return remember(onBack != null) {
        PredictiveBack(
            if (onBack == null) Modifier else Modifier.graphicsLayer {
                val p = EaseSoft.transform(progress.value)
                if (p > 0f) {
                    val s = 1f - 0.09f * p
                    scaleX = s; scaleY = s
                    val dir = if (edgeLeft.value != rtl) 1f else -1f
                    translationX = dir * 22.dp.toPx() * p
                    transformOrigin = TransformOrigin(if (dir > 0) 0.8f else 0.2f, 0.5f)
                    shape = RoundedCornerShape((30 * p).dp)
                    clip = true
                    alpha = 1f - 0.15f * p
                }
            }
        )
    }
}

/**
 * Section label in the site's style ("JELZÉSEK"): Inter 500, upper case, tracked 0.16 em, with a
 * short terracotta rule; [large] keeps the rule longer for the page's main sections.
 */
@Composable
fun SectionHeader(text: String, modifier: Modifier = Modifier, large: Boolean = false, trailing: (@Composable () -> Unit)? = null) {
    Row(
        modifier
            .fillMaxWidth()
            .entrance(distance = 12f)
            .padding(start = 4.dp, end = 4.dp, top = 6.dp, bottom = 12.dp)
            .heightIn(min = 24.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(Modifier.width(if (large) 18.dp else 10.dp).height(2.dp).clip(CircleShape).background(SfPalette.Terra))
        Spacer(Modifier.width(10.dp))
        Text(
            eyebrowText(text),
            style = Sf.eyebrow,
            color = SfPalette.Ink2,
            modifier = Modifier
                .weight(1f)
                .semantics { heading() }
        )
        trailing?.invoke()
    }
}

/**
 * A card: forest green (site `.note-card--green`) by default, or a sand "light moment" (site
 * `.scard`) when [paper] is true, with green ink inside. Rises in with the page.
 */
@Composable
fun SurfaceCard(
    modifier: Modifier = Modifier,
    shape: androidx.compose.ui.graphics.Shape = Sf.cardShape,
    raised: Boolean = false,
    paper: Boolean = false,
    padding: PaddingValues = PaddingValues(22.dp),
    /** 3.7.4: one band of light glides across the card once it has settled (the hero day card). */
    sheen: Boolean = false,
    content: @Composable ColumnScope.() -> Unit
) {
    CompositionLocalProvider(LocalSf provides if (paper) PaperColors else NightColors) {
        Column(
            modifier
                .fillMaxWidth()
                .entrance()
                .then(if (paper) Modifier.paper(shape) else Modifier.surface(shape, raised))
                .then(if (sheen) Modifier.sheenOnce(delayMs = 1300, strength = if (paper) 0.5f else 0.12f) else Modifier)
                .padding(padding),
            content = content
        )
    }
}

/** Grouped list on one card: label above, rows inside, footer below. */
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
        CompositionLocalProvider(LocalSf provides if (paper) PaperColors else NightColors) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .entrance()
                    .then(if (paper) Modifier.paper(Sf.groupShape) else Modifier.surface(Sf.groupShape))
                    .padding(vertical = 4.dp),
                content = content
            )
        }
        if (footer != null) {
            Text(
                footer,
                style = MaterialTheme.typography.bodySmall,
                color = Sf.colors.muted,
                modifier = Modifier.padding(start = 10.dp, end = 10.dp, top = 10.dp)
            )
        }
        Spacer(Modifier.height(Sf.groupGap))
    }
}

@Composable
fun RowDivider(inset: Boolean = true) {
    HorizontalDivider(
        modifier = Modifier.padding(start = if (inset) 68.dp else Sf.rowPadding, end = Sf.rowPadding),
        thickness = 1.dp,
        color = Sf.colors.separator
    )
}

/**
 * Icon well (site `.kid__ico`): the glyph on a soft square. [tint] colours the glyph only, and only
 * for meaning (attention, an error); the well stays neutral.
 */
@Composable
fun IconTile(
    icon: ImageVector,
    tint: Color = Sf.colors.ink,
    size: Dp = 36.dp,
    shape: androidx.compose.ui.graphics.Shape = Sf.iconTileShape,
    iconSize: Dp = 19.dp
) {
    val onPaper = !Sf.colors.isDark
    Box(
        Modifier
            .size(size)
            .clip(shape)
            .background(if (onPaper) Color(0xFFECE4D4) else SfPalette.Raised)
            .then(if (onPaper) Modifier else Modifier.border(1.dp, SfPalette.Hairline, shape)),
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
            IconTile(icon, tint = iconTint ?: Sf.colors.ink)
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

/**
 * A row that opens and closes what follows it: the chevron points down while closed and turns up
 * once when it opens. For rarely needed details, so a page starts with what matters.
 */
@Composable
fun ExpandRow(
    title: String,
    expanded: Boolean,
    onToggle: () -> Unit,
    subtitle: String? = null,
    icon: ImageVector? = null
) {
    val reduce = rememberReduceMotion()
    val turn = animateFloatAsState(if (expanded) -90f else 90f, if (reduce) tween(0) else tween(260, easing = EaseOutExpo), label = "expand")
    GroupRow(
        title = title,
        subtitle = subtitle,
        icon = icon,
        onClick = onToggle,
        modifier = Modifier.semantics {
            if (expanded) collapse { onToggle(); true } else expand { onToggle(); true }
        },
        trailing = {
            Icon(
                SfIcons.Chevron,
                contentDescription = null,
                tint = Sf.colors.muted,
                modifier = Modifier.padding(start = 8.dp).size(18.dp).graphicsLayer { rotationZ = turn.value }
            )
        }
    )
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
            .toggleable(value = checked, enabled = enabled, role = Role.Switch) {
                if (checked) haptics.tick() else haptics.confirm()
                onCheckedChange(it)
            }
            .alpha(if (enabled) 1f else 0.45f)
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
        SfSwitch(checked)
    }
}

/**
 * The site's toggle (`.pill-chip__ok`): a sage track with a warm-white knob that springs across and
 * a check that appears on it. Off: a hairline track. Drawn, so the knob moves in the draw phase.
 */
@Composable
fun SfSwitch(checked: Boolean, modifier: Modifier = Modifier) {
    val reduce = rememberReduceMotion()
    val p by animateFloatAsState(
        if (checked) 1f else 0f,
        if (reduce) tween(0) else spring(dampingRatio = 0.62f, stiffness = 520f),
        label = "switch"
    )
    val onPaper = !Sf.colors.isDark
    val offTrack = if (onPaper) Color(0x1F2E3A2F) else SfPalette.Raised
    val offLine = if (onPaper) Color(0x332E3A2F) else SfPalette.Line2
    val onTrack = SfPalette.Sage
    Canvas(modifier.size(width = 52.dp, height = 32.dp)) {
        val h = size.height
        val w = size.width
        val r = CornerRadius(h / 2)
        val c = p.coerceIn(0f, 1f)
        drawRoundRect(offTrack, cornerRadius = r)
        drawRoundRect(onTrack.copy(alpha = c), cornerRadius = r)
        if (c < 1f) drawRoundRect(offLine.copy(alpha = offLine.alpha * (1f - c)), cornerRadius = r, style = Stroke(1.dp.toPx()))
        val knobR = h / 2 - 4.dp.toPx()
        val x = h / 2 + (w - h) * p
        drawCircle(Color.Black.copy(alpha = 0.18f), knobR, Offset(x, h / 2 + 1.5.dp.toPx()))
        drawCircle(if (c > 0.5f || onPaper) Color(0xFFFBF8F1) else SfPalette.Ink2, knobR, Offset(x, h / 2))
        if (c > 0.05f) {
            val s = knobR * 0.5f
            drawLine(onTrack.copy(alpha = c), Offset(x - s * 0.9f, h / 2), Offset(x - s * 0.2f, h / 2 + s * 0.7f), strokeWidth = 2.dp.toPx(), cap = StrokeCap.Round)
            drawLine(onTrack.copy(alpha = c), Offset(x - s * 0.2f, h / 2 + s * 0.7f), Offset(x + s, h / 2 - s * 0.6f), strokeWidth = 2.dp.toPx(), cap = StrokeCap.Round)
        }
    }
}

/**
 * The one primary action of a screen: the site's terracotta pill (`.btn--terra`) with a soft
 * warm shadow under it; it presses in on a spring.
 */
@Composable
fun PrimaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    icon: ImageVector? = null,
    height: Dp = 54.dp
) {
    val haptics = rememberHaptics()
    val interaction = remember { MutableInteractionSource() }
    val fill by animateColorAsState(if (enabled) SfPalette.Button else SfPalette.Raised, tween(240), label = "primaryFill")
    val fg = if (enabled) SfPalette.OnButton else SfPalette.Muted
    Row(
        modifier
            .fillMaxWidth()
            .heightIn(min = height)
            .pressScale(interaction, 0.97f)
            .then(
                if (enabled) Modifier.shadow(12.dp, Sf.buttonShape, clip = false, ambientColor = SfPalette.Terra, spotColor = SfPalette.Terra)
                else Modifier
            )
            .clip(Sf.buttonShape)
            .background(fill)
            .drawBehind {
                if (enabled) drawLine(Color.White.copy(alpha = 0.18f), Offset(size.height / 2, 0.5.dp.toPx()), Offset(size.width - size.height / 2, 0.5.dp.toPx()), 1.dp.toPx())
            }
            .clickable(interaction, androidx.compose.material.ripple.rememberRipple(color = Color.White), enabled = enabled, role = Role.Button) { haptics.tap(); onClick() }
            .padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (icon != null) {
            Icon(icon, contentDescription = null, tint = fg, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
        }
        Text(
            text,
            style = MaterialTheme.typography.labelLarge,
            color = fg,
            textAlign = TextAlign.Center,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis
        )
    }
}

/** Pill button: off-white fill ("Mehet"; green ink on a sand card), or a hairline ring ("Most nem"). */
@Composable
fun CapsuleButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    filled: Boolean = false,
    icon: ImageVector? = null,
    height: Dp = 48.dp
) {
    val onPaper = !Sf.colors.isDark
    val fg = when {
        filled && onPaper -> SfPalette.Paper
        filled -> SfPalette.OnPill
        else -> Sf.colors.ink
    }
    val haptics = rememberHaptics()
    val interaction = remember { MutableInteractionSource() }
    Row(
        modifier
            .heightIn(min = height)
            .pressScale(interaction)
            .clip(Sf.buttonShape)
            .then(
                when {
                    filled && onPaper -> Modifier.background(SfPalette.PaperInk)
                    filled -> Modifier.background(SfPalette.Pill)
                    else -> Modifier.background(Sf.colors.raised).border(1.dp, if (onPaper) Color(0x332E3A2F) else SfPalette.Line2, Sf.buttonShape)
                }
            )
            .clickable(interaction, androidx.compose.material.ripple.rememberRipple(), role = Role.Button) { haptics.tap(); onClick() }
            .padding(horizontal = 14.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (icon != null) {
            Icon(icon, contentDescription = null, tint = fg, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
        }
        Text(
            text,
            style = MaterialTheme.typography.labelLarge,
            color = fg,
            textAlign = TextAlign.Center,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis
        )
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
            if (done) SecondaryLabel(copiedText, SfIcons.Check, Sf.colors.ok)
            else SecondaryLabel(text, Icons.Outlined.ContentCopy, color)
        }
    }
}

@Composable
private fun SecondaryButtonFrame(onClick: () -> Unit, modifier: Modifier, content: @Composable BoxScope.() -> Unit) {
    val haptics = rememberHaptics()
    val interaction = remember { MutableInteractionSource() }
    Box(
        modifier
            .fillMaxWidth()
            .heightIn(min = Sf.minTouch)
            .pressScale(interaction, 0.98f)
            .clip(Sf.buttonShape)
            .clickable(interaction, androidx.compose.material.ripple.rememberRipple(), role = Role.Button) { haptics.tick(); onClick() },
        contentAlignment = Alignment.Center,
        content = content
    )
}

@Composable
private fun SecondaryLabel(text: String, icon: ImageVector?, color: Color) {
    if (icon == null) {
        Text(
            text,
            style = MaterialTheme.typography.labelLarge,
            color = color,
            textAlign = TextAlign.Center,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis
        )
        return
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, contentDescription = null, tint = color, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(8.dp))
        Text(
            text,
            style = MaterialTheme.typography.labelLarge,
            color = color,
            textAlign = TextAlign.Center,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis
        )
    }
}

/** Choice chip: a hairline pill; selected = a sand pill with green ink and a check. */
@Composable
fun GlassChip(
    text: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null
) {
    val haptics = rememberHaptics()
    val interaction = remember { MutableInteractionSource() }
    val bg by animateColorAsState(if (selected) SfPalette.Sand2 else SfPalette.Raised, tween(220), label = "chipBg")
    val fg by animateColorAsState(if (selected) SfPalette.PaperInk else SfPalette.Ink, tween(220), label = "chipFg")
    Row(
        modifier
            .heightIn(min = 40.dp)
            .pressScale(interaction)
            .clip(Sf.chipShape)
            .background(bg)
            .then(if (selected) Modifier else Modifier.border(1.dp, SfPalette.Line2, Sf.chipShape))
            .clickable(interaction, androidx.compose.material.ripple.rememberRipple(), role = Role.Checkbox) { haptics.tick(); onClick() }
            .semantics { this.selected = selected }
            .padding(horizontal = 15.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        val leading = if (selected) SfIcons.Check16 else icon
        if (leading != null) {
            Icon(leading, contentDescription = null, tint = fg, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(6.dp))
        }
        Text(text, style = MaterialTheme.typography.labelMedium.copy(fontSize = 13.5.sp), color = fg)
    }
}

/** Quiet fact inside a card ("Keret: 2 óra"): a soft pill (site `.pcard--ring em`), not interactive. */
@Composable
fun InfoChip(text: String, icon: ImageVector, modifier: Modifier = Modifier) {
    val onPaper = !Sf.colors.isDark
    Row(
        modifier
            .heightIn(min = 30.dp)
            .clip(Sf.chipShape)
            .background(if (onPaper) Color(0xFFECE4D5) else SfPalette.Raised)
            .padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, contentDescription = null, tint = Sf.colors.secondary, modifier = Modifier.size(14.dp))
        Spacer(Modifier.width(6.dp))
        Text(text, style = MaterialTheme.typography.labelMedium, color = Sf.colors.ink)
    }
}

/**
 * The day ring (site `.kid__ring`): a soft track and the used time as a terracotta arc with a
 * round end and a small lamp at its head; twelve faint hour ticks outside. On first show the arc
 * sweeps from zero (1.2 s); later changes glide. Amber in the last tenth, red at the limit.
 * [progress] is used / limit.
 */
@Composable
fun TimeRing(
    progress: Float,
    size: Dp,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    val over = progress >= 1f
    val target = progress.coerceIn(0f, 1f)
    val reduce = rememberReduceMotion()
    val sweep = remember { Animatable(if (reduce) target else 0f) }
    LaunchedEffect(target, reduce) {
        if (reduce) sweep.snapTo(target) else sweep.animateTo(target, tween(1200, easing = EaseOutExpo))
    }
    val arcColor = when {
        over -> SfPalette.Negative
        target >= WARN_AT -> SfPalette.Attention
        else -> SfPalette.Primary
    }
    val onPaper = !Sf.colors.isDark
    val track = if (onPaper) Color(0xFFE7DDCB) else Color.White.copy(alpha = 0.09f)
    val tick = if (onPaper) Color(0x552E3A2F) else Color.White.copy(alpha = 0.22f)
    // 3.7.4: sand at the tail, the arc's colour at the head (where the sweep ends). Built once per
    // target: the sweep gradient centres itself, so no brush is made per frame.
    val tail = if (over) arcColor.copy(alpha = 0.55f) else SfPalette.SandLight
    val arcBrush = remember(target, arcColor, tail) {
        val end = target.coerceAtLeast(0.01f)
        // The round cap behind 0° lies at the end of the sweep, so the gradient turns back to the
        // tail colour half way through the unused part; otherwise the start shows a terracotta wedge.
        val turn = (end + 1f) / 2f
        if (end < 0.97f) Brush.sweepGradient(0f to tail, end to arcColor, turn to arcColor, turn to tail, 1f to tail)
        else Brush.sweepGradient(0f to tail, end to arcColor, 1f to arcColor)
    }
    Box(modifier.size(size), contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(size)) {
            val d = this.size.minDimension
            val stroke = d * 0.072f
            val tickOuter = d / 2
            val tickLen = d * 0.035f
            val ringRadius = tickOuter - tickLen - d * 0.03f - stroke / 2
            val c = center
            for (i in 0 until 12) {
                val a = Math.toRadians(i * 30.0 - 90.0)
                val cos = kotlin.math.cos(a).toFloat()
                val sin = kotlin.math.sin(a).toFloat()
                drawLine(
                    tick,
                    Offset(c.x + cos * (tickOuter - tickLen), c.y + sin * (tickOuter - tickLen)),
                    Offset(c.x + cos * tickOuter, c.y + sin * tickOuter),
                    strokeWidth = d * 0.008f,
                    cap = StrokeCap.Round
                )
            }
            val topLeft = Offset(c.x - ringRadius, c.y - ringRadius)
            val arcSize = Size(ringRadius * 2, ringRadius * 2)
            drawArc(track, 0f, 360f, false, topLeft, arcSize, style = Stroke(stroke))
            val p = sweep.value
            if (p > 0.001f) {
                // A soft glow under the arc, then the arc itself, both turned so 0° is at the top.
                rotate(-90f, pivot = c) {
                    drawArc(arcColor.copy(alpha = if (onPaper) 0.10f else 0.16f), 0f, 360f * p, false, topLeft, arcSize,
                        style = Stroke(stroke * 2.1f, cap = StrokeCap.Round))
                    drawArc(arcBrush, 0f, 360f * p, false, topLeft, arcSize, style = Stroke(stroke, cap = StrokeCap.Round))
                }
                // The lamp at the arc's head.
                val a = Math.toRadians(360.0 * p - 90.0)
                val head = Offset(c.x + kotlin.math.cos(a).toFloat() * ringRadius, c.y + kotlin.math.sin(a).toFloat() * ringRadius)
                drawCircle(Brush.radialGradient(listOf(arcColor.copy(alpha = 0.45f), Color.Transparent), center = head, radius = stroke * 1.6f), radius = stroke * 1.6f, center = head)
                drawCircle(if (onPaper) Color(0xFFFBF8F1) else SfPalette.Ink, radius = stroke * 0.22f, center = head)
            }
        }
        content()
    }
}

/** Quick action ("+15 perc"): a dark tile with a disc; active = a terracotta disc. Presses in. */
@Composable
fun QuickTile(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    active: Boolean = false
) {
    val haptics = rememberHaptics()
    val interaction = remember { MutableInteractionSource() }
    val disc by animateColorAsState(if (active) SfPalette.Primary else SfPalette.Terra.copy(alpha = 0.16f), tween(260), label = "tileDisc")
    val reduceHop = rememberReduceMotion()
    val hop = remember { Animatable(0f) }
    var taps by remember { mutableIntStateOf(0) }
    val activeDesc = stringResource(R.string.state_active)
    LaunchedEffect(taps) {
        if (taps == 0 || reduceHop) return@LaunchedEffect
        hop.snapTo(0f)
        hop.animateTo(1f, tween(520, easing = LinearEasing))
    }
    Column(
        modifier
            .entrance()
            .pressScale(interaction, 0.94f)
            .surface(Sf.tileShape)
            .clickable(interaction, androidx.compose.material.ripple.rememberRipple(), role = Role.Button) { haptics.confirm(); taps++; onClick() }
            .semantics { if (active) stateDescription = activeDesc }
            .padding(vertical = 16.dp, horizontal = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        val reduceMotion = rememberReduceMotion()
        Box(
            Modifier
                .size(48.dp)
                .graphicsLayer {
                    // One hop: up 6 dp and back with a small squash on landing; still at rest.
                    val t = hop.value
                    val up = if (t < 0.45f) EaseOutExpo.transform(t / 0.45f) else 1f - EaseSoft.transform((t - 0.45f) / 0.55f)
                    translationY = if (t in 0.001f..0.999f) -6.dp.toPx() * up else 0f
                    val squash = if (t > 0.8f && t < 1f) 1f + 0.06f * kotlin.math.sin((t - 0.8f) / 0.2f * Math.PI).toFloat() else 1f
                    scaleX = squash
                    scaleY = 2f - squash
                }
                .clip(CircleShape)
                .background(disc)
                .border(1.dp, if (active) Color.White.copy(alpha = 0.25f) else SfPalette.Terra.copy(alpha = 0.22f), CircleShape),
            contentAlignment = Alignment.Center
        ) {
            // Pause ↔ play, moon ↔ sun: the glyph morphs once when it changes, never on first show.
            AnimatedContent(
                targetState = icon,
                transitionSpec = { morphTransform(reduceMotion) },
                contentAlignment = Alignment.Center,
                label = "quickTileIcon"
            ) { glyph ->
                Icon(glyph, contentDescription = null, tint = if (active) SfPalette.OnPrimary else SfPalette.Terra, modifier = Modifier.size(21.dp))
            }
        }
        Text(
            label,
            style = MaterialTheme.typography.labelMedium,
            color = SfPalette.Ink,
            textAlign = TextAlign.Center,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis
        )
    }
}

/** A stat (site `.kid__stats`): a heavy figure over a small label, on a soft well. */
@Composable
fun StatTile(label: String, value: String, modifier: Modifier = Modifier) {
    val onPaper = !Sf.colors.isDark
    val wellShape = RoundedCornerShape(18.dp)
    Column(
        modifier
            .clip(wellShape)
            .background(if (onPaper) PaperWell else NightWell)
            .border(1.dp, if (onPaper) PaperWellRim else NightWellRim, wellShape)
            .padding(horizontal = 16.dp, vertical = 13.dp)
            .semantics(mergeDescendants = true) {}
    ) {
        Text(value, style = MaterialTheme.typography.titleLarge, color = Sf.colors.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Spacer(Modifier.height(2.dp))
        Text(label, style = MaterialTheme.typography.bodySmall, color = Sf.colors.secondary)
    }
}

private val NightWell = Brush.verticalGradient(listOf(Color(0x17F1EDE3), Color(0x09F1EDE3)))
private val NightWellRim = Brush.verticalGradient(listOf(Color(0x24F1EDE3), Color.Transparent))
private val PaperWell = Brush.verticalGradient(listOf(Color(0xFFF3EDE1), Color(0xFFEBE3D3)))
private val PaperWellRim = Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.9f), Color.Transparent))

/** The child's initial on a sand disc (default 46 dp). */
@Composable
fun Avatar(initial: String, modifier: Modifier = Modifier, size: Dp = 46.dp) {
    val fontSize = if (size <= 40.dp) 17.sp else 21.sp
    val lineHeight = if (size <= 40.dp) 20.sp else 24.sp
    Box(
        modifier
            .size(size)
            .clip(CircleShape)
            .background(Brush.linearGradient(listOf(SfPalette.Sand2, SfPalette.Sand)))
            .border(1.dp, Color.White.copy(alpha = 0.5f), CircleShape),
        contentAlignment = Alignment.Center
    ) {
        Text(initial, style = MaterialTheme.typography.headlineSmall.copy(fontSize = fontSize, lineHeight = lineHeight), color = SfPalette.PaperInk)
    }
}

/**
 * The signature: the opaque black plate the screen protection puts over content, drawn small
 * wherever SafeFrame talks about covering something (signals, the protection card).
 */
@Composable
fun PlateMark(size: Dp = 36.dp, modifier: Modifier = Modifier) {
    val onPaper = !Sf.colors.isDark
    Box(
        modifier
            .size(size)
            .clip(Sf.iconTileShape)
            .background(if (onPaper) Color(0xFFECE4D4) else SfPalette.Raised),
        contentAlignment = Alignment.Center
    ) {
        Box(
            Modifier
                .size(width = size * 0.58f, height = size * 0.40f)
                .clip(RoundedCornerShape(3.dp))
                .background(SfPalette.Plate)
                .border(1.dp, SfPalette.Sand.copy(alpha = 0.35f), RoundedCornerShape(3.dp)),
            contentAlignment = Alignment.Center
        ) {
            ShieldMark(Modifier.size(width = size * 0.13f, height = size * 0.15f), color = SfPalette.Sand.copy(alpha = 0.75f))
        }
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
            .drawBehind {
                drawCircle(color.copy(alpha = 0.22f), radius = size.minDimension * 0.5f)
                drawCircle(color, radius = size.minDimension * 0.3f)
            }
    )
}

@Composable
fun EmptyState(icon: ImageVector, title: String, body: String, modifier: Modifier = Modifier) {
    Column(
        modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp, vertical = 30.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Box(Modifier.size(48.dp).clip(CircleShape).background(Sf.colors.raised), contentAlignment = Alignment.Center) {
            Icon(icon, contentDescription = null, tint = Sf.colors.secondary, modifier = Modifier.size(22.dp))
        }
        Spacer(Modifier.height(4.dp))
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
        Text(eyebrowText(label), style = Sf.eyebrow, color = Sf.colors.secondary)
        Spacer(Modifier.height(8.dp))
        Text(value, style = MaterialTheme.typography.headlineSmall, color = Sf.colors.ink)
        if (progress != null) {
            Spacer(Modifier.height(14.dp))
            ProgressBar(progress)
        }
        if (detail != null) {
            Spacer(Modifier.height(10.dp))
            Text(detail, style = MaterialTheme.typography.bodyMedium, color = Sf.colors.secondary)
        }
    }
}

/** Share of the limit from which rings and bars turn amber (2.7.0). */
const val WARN_AT = 0.9f

/** Lamp bar on the soft track; fills in on first show; amber near the limit, red at it. */
@Composable
fun ProgressBar(progress: Float, modifier: Modifier = Modifier, height: Dp = 6.dp) {
    val p = progress.coerceIn(0f, 1f)
    val color = when {
        p >= 1f -> SfPalette.Negative
        p >= WARN_AT -> SfPalette.Attention
        else -> SfPalette.Primary
    }
    val reduce = rememberReduceMotion()
    val fill = remember { Animatable(if (reduce) p else 0f) }
    LaunchedEffect(p, reduce) { if (reduce) fill.snapTo(p) else fill.animateTo(p, tween(900, easing = EaseOutExpo)) }
    val track = Sf.colors.raised
    Canvas(modifier.fillMaxWidth().height(height)) {
        val r = CornerRadius(size.height / 2)
        drawRoundRect(track, cornerRadius = r)
        val w = size.width * fill.value
        if (w > 0f) drawRoundRect(color, size = Size(w.coerceAtLeast(size.height), size.height), cornerRadius = r)
    }
}

/** Bottom area for a screen's single primary action (onboarding, PIN), over a soft night fade. */
@Composable
fun BottomActions(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = Sf.gutter, vertical = 12.dp)
            .widthIn(max = 640.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
        content = content
    )
}

/** Item for [TabBar]; [badge] puts a terracotta dot on the icon (2.7.0: new signals). */
data class TabItem(val label: String, val icon: ImageVector, val badge: Boolean = false, val badgeDescription: String? = null)

/**
 * 2.7.0: the week as seven bars, oldest first, today last and in the accent colour. A day over
 * its limit is red; [limits] holds each day's limit (0 = none). The bars grow in once, one after
 * another (2.16).
 */
@Composable
fun WeekBars(week: List<Int>, limits: List<Int>, dayLabels: List<String>, description: String, modifier: Modifier = Modifier) {
    if (week.isEmpty()) return
    val top = maxOf(week.max(), limits.maxOrNull() ?: 0, 60).toFloat()
    val reduce = rememberReduceMotion()
    val grow = remember { Animatable(if (reduce) 1f else 0f) }
    LaunchedEffect(Unit) { if (!reduce) grow.animateTo(1f, tween(1400, easing = LinearEasing)) }
    val onPaper = !Sf.colors.isDark
    val rest = if (onPaper) Color(0x552E3A2F) else SfPalette.Sand.copy(alpha = 0.38f)
    val trackColor = if (onPaper) Color(0x142E3A2F) else Color.White.copy(alpha = 0.05f)
    val limitColor = if (onPaper) Color(0x662E3A2F) else Color.White.copy(alpha = 0.35f)
    Column(modifier.fillMaxWidth().semantics(mergeDescendants = true) { contentDescription = description }) {
        Canvas(Modifier.fillMaxWidth().height(104.dp)) {
            val n = week.size
            val slot = size.width / n
            val barW = slot * 0.46f
            for (i in 0 until n) {
                val limit = limits.getOrElse(i) { 0 }
                val local = ((grow.value * 1400f - i * 70f) / 820f).coerceIn(0f, 1f)
                val h = (week[i] / top).coerceIn(0f, 1f) * size.height * EaseOutExpo.transform(local)
                val color = when {
                    limit > 0 && week[i] > limit -> SfPalette.Negative
                    i == n - 1 -> SfPalette.Primary
                    else -> rest
                }
                val x = slot * i + (slot - barW) / 2
                drawRoundRect(trackColor, Offset(x, 0f), Size(barW, size.height), CornerRadius(barW / 2))
                if (h > 0f) drawRoundRect(color, Offset(x, size.height - h), Size(barW, h), CornerRadius(barW / 2))
                if (limit > 0) {
                    val y = size.height - (limit / top).coerceIn(0f, 1f) * size.height
                    drawLine(limitColor, Offset(x - 3f, y), Offset(x + barW + 3f, y), strokeWidth = 2f)
                }
            }
        }
        Spacer(Modifier.height(8.dp))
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

/** 2.7.0: a small terracotta "ÚJ" pill next to something the parent has not seen yet. */
@Composable
fun NewPill(text: String, modifier: Modifier = Modifier) {
    Box(
        modifier
            .clip(Sf.chipShape)
            .background(SfPalette.Primary)
            .padding(horizontal = 8.dp, vertical = 2.dp)
    ) {
        Text(eyebrowText(text), style = MaterialTheme.typography.labelSmall, color = SfPalette.OnPrimary)
    }
}

/**
 * The tab bar: a floating night pill with a hairline (site `.kid__nav`). The selected tab is an
 * off-white pill that springs from tab to tab and widens to show its label; the others are icons
 * (their labels are for TalkBack). The pill moves in the draw phase: a tap animates one layer.
 */
@Composable
fun TabBar(items: List<TabItem>, selected: Int, onSelect: (Int) -> Unit, modifier: Modifier = Modifier) {
    val reduce = rememberReduceMotion()
    val lefts = remember(items.size) { FloatArray(items.size) }
    val widths = remember(items.size) { FloatArray(items.size) }
    var measured by remember { mutableIntStateOf(0) }
    val spec = if (reduce) tween<Float>(0) else spring(dampingRatio = 0.74f, stiffness = 420f)
    val targetLeft = if (measured > 0) lefts.getOrElse(selected) { 0f } else 0f
    val targetWidth = if (measured > 0) widths.getOrElse(selected) { 0f } else 0f
    val left by animateFloatAsState(targetLeft, spec, label = "tabLeft")
    val width by animateFloatAsState(targetWidth, spec, label = "tabWidth")
    Box(
        modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        contentAlignment = Alignment.Center
    ) {
        Box(
            Modifier
                .clip(RoundedCornerShape(34.dp))
                .background(Brush.verticalGradient(listOf(Color(0xF21C2620), Color(0xF2121914))))
                .border(1.dp, SfPalette.Line2, RoundedCornerShape(34.dp))
                .padding(6.dp)
        ) {
            Canvas(Modifier.matchParentSize()) {
                if (width > 0f) {
                    drawRoundRect(SfPalette.Pill, Offset(left, 0f), Size(width, size.height), CornerRadius(size.height / 2))
                }
            }
            Row(
                horizontalArrangement = Arrangement.spacedBy(2.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                items.forEachIndexed { i, item ->
                    TabCell(item, i == selected, reduce, onPlacedX = { x, w ->
                        if (lefts[i] != x || widths[i] != w) { lefts[i] = x; widths[i] = w; measured++ }
                    }) { onSelect(i) }
                }
            }
        }
    }
}

@Composable
private fun RowScope.TabCell(item: TabItem, selected: Boolean, reduce: Boolean, onPlacedX: (Float, Float) -> Unit, onClick: () -> Unit) {
    val haptics = rememberHaptics()
    val interaction = remember { MutableInteractionSource() }
    val fg by animateColorAsState(if (selected) SfPalette.OnPill else SfPalette.Ink.copy(alpha = 0.78f), tween(200), label = "tabFg")
    Row(
        Modifier
            .heightIn(min = 48.dp)
            .onPlaced { onPlacedX(it.positionInParent().x, it.size.width.toFloat()) }
            .pressScale(interaction, 0.92f)
            .clip(RoundedCornerShape(24.dp))
            .clickable(interaction, null, role = Role.Tab) { if (!selected) haptics.tick(); onClick() }
            .semantics {
                this.selected = selected
                contentDescription = listOfNotNull(item.label, item.badgeDescription.takeIf { item.badge }).joinToString(", ")
            }
            .then(if (reduce) Modifier else Modifier.animateContentSize(spring(dampingRatio = 0.8f, stiffness = 500f)))
            .padding(horizontal = if (selected) 18.dp else 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box {
            Icon(item.icon, contentDescription = null, tint = fg, modifier = Modifier.size(20.dp))
            if (item.badge) {
                Box(
                    Modifier
                        .align(Alignment.TopEnd)
                        .size(9.dp)
                        .clip(CircleShape)
                        .background(SfPalette.Primary)
                        .border(1.5.dp, SfPalette.Deep, CircleShape)
                )
            }
        }
        if (selected) {
            Spacer(Modifier.width(8.dp))
            Text(item.label, style = Sf.label, color = fg, maxLines = 1)
        }
    }
}

/** Mirrors a directional icon (chevron) in right-to-left layouts. */
@Composable
private fun Modifier.mirrorInRtl(): Modifier =
    if (LocalLayoutDirection.current == LayoutDirection.Rtl)
        this.then(Modifier.graphicsLayer { scaleX = -1f }) else this
