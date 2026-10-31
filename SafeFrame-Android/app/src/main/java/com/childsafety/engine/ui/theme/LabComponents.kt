package com.childsafety.engine.ui.theme

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlin.math.PI
import kotlin.math.sin

// ---------------------------------------------------------------------------------------
// Entrance: staggered fade-up (one-shot, graphicsLayer only; blur-in is intentionally
// dropped - no RenderEffect on large surfaces)
// ---------------------------------------------------------------------------------------

fun Modifier.labReveal(index: Int = 0): Modifier = composed {
    val reduced = LocalReducedMotion.current
    val progress = remember { Animatable(if (reduced) 1f else 0f) }
    LaunchedEffect(Unit) {
        if (!reduced && progress.value < 1f) {
            delay(index * SafeFrameMotion.STAGGER_MS)
            progress.animateTo(1f, tween(SafeFrameMotion.ENTER_MS, easing = SafeFrameMotion.EaseOutExpo))
        }
    }
    graphicsLayer {
        val p = progress.value
        alpha = p
        translationY = (1f - p) * 28.dp.toPx()
    }
}

// ---------------------------------------------------------------------------------------
// Glass surfaces
// ---------------------------------------------------------------------------------------

/** Inner top highlight: a 1px white line fading out at both ends, like `inset 0 1px 0`. */
private fun Modifier.innerTopHighlight(corner: Dp): Modifier = drawWithCache {
    val inset = corner.toPx()
    val brush = Brush.horizontalGradient(
        0f to Color.Transparent, 0.5f to Color.White.copy(alpha = 0.10f), 1f to Color.Transparent,
        startX = inset, endX = size.width - inset
    )
    onDrawBehind {
        drawLine(brush, Offset(inset, 1f), Offset(size.width - inset, 1f), strokeWidth = 1f)
    }
}

@Composable
fun GlassPanel(
    modifier: Modifier = Modifier,
    strong: Boolean = false,
    corner: Dp = 22.dp,
    borderColor: Color = SafeFrameColors.Line,
    contentPadding: PaddingValues = PaddingValues(18.dp),
    verticalArrangement: Arrangement.Vertical = Arrangement.spacedBy(14.dp),
    content: @Composable ColumnScope.() -> Unit
) {
    val shape = RoundedCornerShape(corner)
    Column(
        modifier = modifier
            .clip(shape)
            .background(if (strong) SafeFrameColors.GlassStrong else SafeFrameColors.Glass)
            .border(1.dp, borderColor, shape)
            .innerTopHighlight(corner)
            .padding(contentPadding),
        verticalArrangement = verticalArrangement,
        content = content
    )
}

// ---------------------------------------------------------------------------------------
// Glow border card: rotating conic border + fake glow (stacked strokes, no blur)
// ---------------------------------------------------------------------------------------

@Composable
fun GlowBorderCard(
    clock: DecorClock,
    active: Boolean,
    modifier: Modifier = Modifier,
    corner: Dp = 22.dp,
    content: @Composable ColumnScope.() -> Unit
) {
    val shape = RoundedCornerShape(corner)
    Box(modifier = modifier) {
        // Separate layer: border ticks never re-record the card content
        Spacer(
            Modifier
                .matchParentSize()
                .graphicsLayer()
                .drawWithCache {
                    val r = corner.toPx()
                    val cx = size.width / 2f
                    val cy = size.height / 2f
                    val sweep = android.graphics.SweepGradient(
                        cx, cy,
                        intArrayOf(
                            0, 0,
                            SafeFrameColors.Violet.toArgb(),
                            SafeFrameColors.Cyan.toArgb(),
                            android.graphics.Color.WHITE,
                            0
                        ),
                        floatArrayOf(0f, 0.55f, 0.70f, 0.82f, 0.88f, 0.92f)
                    )
                    val matrix = android.graphics.Matrix()
                    val rect = android.graphics.RectF(0f, 0f, size.width, size.height)
                    val border = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                        style = android.graphics.Paint.Style.STROKE
                        strokeWidth = 1.5f * density
                        shader = sweep
                    }
                    val glow = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                        style = android.graphics.Paint.Style.STROKE
                        shader = sweep
                    }
                    val glowRect = android.graphics.RectF()
                    onDrawBehind {
                        // angle: one turn per 4 s while active; parked at 225° otherwise
                        val angle = if (active) (clock.time % 4f) / 4f * 360f else 225f
                        matrix.setRotate(angle, cx, cy)
                        sweep.setLocalMatrix(matrix)
                        drawIntoCanvas { c ->
                            val nc = c.nativeCanvas
                            if (active) {
                                // Fake 22px blur: three widening strokes with falling alpha
                                for (i in 1..3) {
                                    val spread = i * 4f * density
                                    glow.strokeWidth = spread * 1.6f
                                    glow.alpha = (60 / i)
                                    glowRect.set(-spread / 2f, -spread / 2f, size.width + spread / 2f, size.height + spread / 2f)
                                    nc.drawRoundRect(glowRect, r + spread / 2f, r + spread / 2f, glow)
                                }
                            }
                            border.alpha = if (active) 255 else 110
                            nc.drawRoundRect(rect, r, r, border)
                        }
                    }
                }
        )
        Column(
            modifier = Modifier
                .clip(shape)
                .background(SafeFrameColors.CardInk)
                .padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            content = content
        )
    }
}

// ---------------------------------------------------------------------------------------
// Typography helpers
// ---------------------------------------------------------------------------------------

@Composable
fun GradientAccentText(
    text: String,
    modifier: Modifier = Modifier,
    style: TextStyle = SafeFrameTypography.SerifAccent.copy(fontSize = 28.sp),
    brush: Brush = SafeFrameBrushes.Signature
) {
    Text(text = text, modifier = modifier, style = style.copy(brush = brush))
}

/**
 * Display title with one italic-serif, gradient-filled accent word: "Élő *védelem*".
 * [accent] is appended after [lead] (separated by a space when both are present).
 */
@Composable
fun LabTitle(
    lead: String,
    accent: String,
    modifier: Modifier = Modifier,
    style: TextStyle = SafeFrameTypography.DisplayL,
    trailing: String = ""
) {
    val text = remember(lead, accent, trailing) {
        buildAnnotatedString {
            if (lead.isNotEmpty()) append("$lead ")
            withStyle(
                SpanStyle(
                    fontFamily = SafeFrameFonts.InstrumentSerif,
                    fontStyle = androidx.compose.ui.text.font.FontStyle.Italic,
                    fontWeight = androidx.compose.ui.text.font.FontWeight.Normal,
                    brush = SafeFrameBrushes.Signature
                )
            ) { append(accent) }
            if (trailing.isNotEmpty()) append(" $trailing")
        }
    }
    Text(text = text, style = style, modifier = modifier)
}

/** `01 ── LABEL` with a circular index badge and a small violet gradient rule. */
@Composable
fun LabSectionHeader(
    index: Int,
    label: String,
    modifier: Modifier = Modifier,
    titleLead: String? = null,
    titleAccent: String? = null
) {
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .background(
                        Brush.radialGradient(listOf(SafeFrameColors.Violet.copy(alpha = 0.28f), Color.Transparent))
                    )
                    .border(1.dp, SafeFrameColors.Line, CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Text(index.toString().padStart(2, '0'), style = SafeFrameTypography.Label.copy(letterSpacing = 0.05.em))
            }
            Box(
                Modifier
                    .width(36.dp)
                    .height(1.dp)
                    .background(Brush.horizontalGradient(listOf(SafeFrameColors.Violet, Color.Transparent)))
            )
            Text(
                label.uppercase(),
                style = SafeFrameTypography.Micro.copy(letterSpacing = 0.2.em),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        if (titleAccent != null) {
            LabTitle(lead = titleLead.orEmpty(), accent = titleAccent)
        }
    }
}

// ---------------------------------------------------------------------------------------
// HUD micro-labels & status dot
// ---------------------------------------------------------------------------------------

@Composable
fun HudLabel(text: String, clock: DecorClock, modifier: Modifier = Modifier, caret: Boolean = false) {
    Row(modifier = modifier, verticalAlignment = Alignment.CenterVertically) {
        Text(text.uppercase(), style = SafeFrameTypography.Micro.copy(color = SafeFrameColors.Faint, fontSize = 9.sp))
        if (caret) {
            Spacer(Modifier.width(4.dp))
            Box(
                Modifier
                    .size(width = 5.dp, height = 10.dp)
                    .graphicsLayer {
                        // steps(1) blink, 1 s period
                        alpha = if (!clock.isRunning || (clock.time % 1f) < 0.5f) 1f else 0f
                    }
                    .background(SafeFrameColors.Cyan)
            )
        }
    }
}

/** Cyan status dot with an expanding ring (2 s), ring drawn in its own layer. */
@Composable
fun PulseDot(clock: DecorClock, modifier: Modifier = Modifier, color: Color = SafeFrameColors.Cyan, active: Boolean = true) {
    Spacer(
        modifier
            .size(18.dp)
            .graphicsLayer()
            .drawBehind {
                val c = center
                val dot = 3.5.dp.toPx()
                if (active && clock.isRunning) {
                    val p = (clock.time % 2f) / 2f
                    drawCircle(color.copy(alpha = 0.7f * (1f - p)), radius = dot + p * 7.dp.toPx(), center = c)
                }
                drawCircle(if (active) color else SafeFrameColors.Faint, radius = dot, center = c)
            }
    )
}

@Composable
fun GlassPill(
    modifier: Modifier = Modifier,
    content: @Composable RowScope.() -> Unit
) {
    Row(
        modifier = modifier
            .clip(SafeFrameShapes.Pill)
            .background(SafeFrameColors.Glass)
            .border(1.dp, SafeFrameColors.Line, SafeFrameShapes.Pill)
            .padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        content = content
    )
}

// ---------------------------------------------------------------------------------------
// Buttons
// ---------------------------------------------------------------------------------------

/**
 * `btn-slide`: pill with hairline border; on press a violet then a white fill sweep in from
 * the left and the arrow swaps. Sweep progress is read in the draw phase only.
 */
@Composable
fun SlideButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    accent: Color = SafeFrameColors.Violet,
    prominent: Boolean = false
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val sweep by animateFloatAsState(
        targetValue = if (pressed) 1f else 0f,
        animationSpec = tween(700, easing = SafeFrameMotion.EaseOutExpo),
        label = "slide"
    )
    val textColor by animateColorAsState(
        if (pressed) SafeFrameColors.Bg else if (enabled) SafeFrameColors.White else SafeFrameColors.Faint,
        tween(400),
        label = "slideText"
    )
    val shape = SafeFrameShapes.Pill
    Row(
        modifier = modifier
            .heightIn(min = 56.dp)
            .clip(shape)
            .background(if (prominent) accent.copy(alpha = 0.16f) else Color.Transparent)
            .drawBehind {
                if (sweep > 0f) {
                    // ::before (accent) leads, ::after (white) follows with a delay
                    drawRect(accent, size = Size(size.width * sweep, size.height))
                    val lag = ((sweep - 0.15f) / 0.85f).coerceIn(0f, 1f)
                    drawRect(SafeFrameColors.White, size = Size(size.width * lag, size.height))
                }
            }
            .border(1.dp, if (pressed) SafeFrameColors.White else SafeFrameColors.White.copy(alpha = 0.3f), shape)
            .clickable(
                interactionSource = interaction,
                indication = null,
                enabled = enabled,
                role = Role.Button,
                onClick = onClick
            )
            .padding(start = 22.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Text(
            text = text.uppercase(),
            style = SafeFrameTypography.Label.copy(color = textColor),
            modifier = Modifier.weight(1f, fill = false)
        )
        Box(
            modifier = Modifier
                .size(38.dp)
                .clip(CircleShape)
                .background(if (enabled) accent else SafeFrameColors.GlassStrong),
            contentAlignment = Alignment.Center
        ) {
            Text("→", style = SafeFrameTypography.Label.copy(fontSize = 15.sp), modifier = Modifier.graphicsLayer {
                translationX = sweep * 38.dp.toPx()
            })
            Text("→", style = SafeFrameTypography.Label.copy(fontSize = 15.sp), modifier = Modifier.graphicsLayer {
                translationX = (sweep - 1f) * 38.dp.toPx()
            })
        }
    }
}

/**
 * Magnetic circle toggle (`btn-magnetic`): radial-gradient orb that scales on press and
 * bursts a cyan ring. Running state switches to the cyan/blue "hover" palette.
 */
@Composable
fun MagneticToggle(
    running: Boolean,
    label: String,
    onClick: () -> Unit,
    clock: DecorClock,
    modifier: Modifier = Modifier,
    size: Dp = 136.dp,
    accessibilityLabel: String = label
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        if (pressed) 1.08f else 1f,
        tween(700, easing = SafeFrameMotion.EaseOutExpo),
        label = "magnet"
    )
    val offFill = remember {
        Brush.radialGradient(listOf(SafeFrameColors.VioletSoft, SafeFrameColors.Violet, SafeFrameColors.VioletDeep))
    }
    val onFill = remember {
        Brush.radialGradient(
            0f to Color.White, 0.3f to SafeFrameColors.Cyan, 0.65f to SafeFrameColors.Blue, 1f to SafeFrameColors.VioletDeep
        )
    }
    Box(
        modifier = modifier
            .size(size + 48.dp)
            .semantics { contentDescription = accessibilityLabel },
        contentAlignment = Alignment.Center
    ) {
        // Glow + burst ring (own layer)
        Spacer(
            Modifier
                .matchParentSize()
                .graphicsLayer()
                .drawWithCache {
                    val glowColor = if (running) SafeFrameColors.Cyan else SafeFrameColors.Violet
                    val glow = Brush.radialGradient(
                        0f to glowColor.copy(alpha = 0.45f), 0.55f to glowColor.copy(alpha = 0.12f), 1f to Color.Transparent
                    )
                    onDrawBehind {
                        drawCircle(glow)
                        if (running && clock.isRunning) {
                            val p = (clock.time % 2.4f) / 2.4f
                            val base = this.size.minDimension / 2f - 24.dp.toPx()
                            drawCircle(
                                SafeFrameColors.Cyan.copy(alpha = 0.8f * (1f - p)),
                                radius = base * (1f + 0.35f * p),
                                style = Stroke(1.dp.toPx())
                            )
                        }
                    }
                }
        )
        Box(
            modifier = Modifier
                .size(size)
                .graphicsLayer { scaleX = scale; scaleY = scale }
                .clip(CircleShape)
                .background(if (running) onFill else offFill)
                .border(1.dp, Color.White.copy(alpha = if (running) 0.9f else 0.25f), CircleShape)
                .clickable(interactionSource = interaction, indication = null, role = Role.Button, onClick = onClick),
            contentAlignment = Alignment.Center
        ) {
            Text(
                label.uppercase(),
                style = SafeFrameTypography.Label.copy(
                    fontFamily = SafeFrameFonts.Unbounded,
                    fontSize = 12.sp,
                    color = if (running) SafeFrameColors.Bg else Color.White
                ),
                maxLines = 2
            )
        }
    }
}

// ---------------------------------------------------------------------------------------
// Bottom dock
// ---------------------------------------------------------------------------------------

data class DockTab(val label: String, val icon: ImageVector)

/** Floating glass pill dock; the active tab gets a violet glow and a cyan text-swap. */
@Composable
fun PillDock(
    tabs: List<DockTab>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    val shape = SafeFrameShapes.Pill
    Row(
        modifier = modifier
            .clip(shape)
            .background(SafeFrameColors.DockInk)
            .border(1.dp, SafeFrameColors.Line, shape)
            .innerTopHighlight(28.dp)
            .padding(5.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        tabs.forEachIndexed { i, tab ->
            DockItem(tab, selected = i == selectedIndex, onClick = { onSelect(i) }, modifier = Modifier.weight(1f))
        }
    }
}

@Composable
private fun DockItem(tab: DockTab, selected: Boolean, onClick: () -> Unit, modifier: Modifier) {
    val p by animateFloatAsState(
        if (selected) 1f else 0f,
        tween(550, easing = SafeFrameMotion.EaseOutExpo),
        label = "dock"
    )
    val glow = remember {
        Brush.radialGradient(
            0f to SafeFrameColors.Violet.copy(alpha = 0.55f),
            0.7f to SafeFrameColors.Blue.copy(alpha = 0.14f),
            1f to Color.Transparent
        )
    }
    Box(
        modifier = modifier
            .heightIn(min = 52.dp)
            .clip(SafeFrameShapes.Pill)
            .drawBehind {
                if (p > 0f) {
                    // radial glow rising from below, scale .6 -> 1
                    val r = size.maxDimension * (0.35f + 0.4f * p)
                    drawCircle(glow, radius = r, center = Offset(size.width / 2f, size.height * 1.05f), alpha = p)
                }
            }
            .clickable(role = Role.Tab, onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Icon(
                tab.icon,
                contentDescription = null,
                tint = if (selected) SafeFrameColors.Cyan else SafeFrameColors.Muted,
                modifier = Modifier.size(18.dp)
            )
            // Text-swap: white label slides up, cyan copy slides in from below
            Box(Modifier.clip(RoundedCornerShape(2.dp))) {
                val style = SafeFrameTypography.Micro.copy(letterSpacing = 0.12.em, color = SafeFrameColors.White)
                Text(tab.label.uppercase(), style = style, maxLines = 1, modifier = Modifier.graphicsLayer {
                    translationY = -p * size.height
                    alpha = 1f - p
                })
                Text(tab.label.uppercase(), style = style.copy(color = SafeFrameColors.Cyan), maxLines = 1,
                    modifier = Modifier.graphicsLayer {
                        translationY = (1f - p) * size.height
                        alpha = p
                    })
            }
        }
    }
}

// ---------------------------------------------------------------------------------------
// Data display
// ---------------------------------------------------------------------------------------

/** Hero stat: hairline left border, Unbounded value, mono caption. */
@Composable
fun LabStat(value: String, label: String, modifier: Modifier = Modifier) {
    Row(modifier = modifier) {
        Box(Modifier.width(1.dp).height(44.dp).background(SafeFrameColors.Line))
        Column(Modifier.padding(start = 10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(value, style = SafeFrameTypography.ValueS, maxLines = 1)
            Text(label.uppercase(), style = SafeFrameTypography.Micro.copy(fontSize = 9.sp), maxLines = 2)
        }
    }
}

/**
 * Equalizer bars (glow-card__bars): amplitude follows [energy] (0..1, from real FPS/latency),
 * oscillation comes from the shared clock. Flat when inactive.
 */
@Composable
fun EqualizerBars(clock: DecorClock, energy: Float, active: Boolean, modifier: Modifier = Modifier) {
    val phases = remember { floatArrayOf(0f, 0.21f, 0.5f, 0.07f, 0.64f, 0.36f, 0.79f) }
    Spacer(
        modifier
            .fillMaxWidth()
            .height(38.dp)
            .graphicsLayer()
            .drawWithCache {
                val brush = Brush.verticalGradient(listOf(SafeFrameColors.Cyan, SafeFrameColors.Violet))
                val gap = 4.dp.toPx()
                val barW = (size.width - gap * (phases.size - 1)) / phases.size
                val radius = CornerRadius(2.dp.toPx())
                onDrawBehind {
                    val e = energy.coerceIn(0.15f, 1f)
                    for (i in phases.indices) {
                        val osc = if (active && clock.isRunning) {
                            (sin((clock.time / 1.4f + phases[i]) * 2f * PI.toFloat()) + 1f) / 2f
                        } else 0.5f
                        val level = if (active) (0.2f + 0.8f * osc) * e else 0.12f
                        val h = size.height * level.coerceIn(0.08f, 1f)
                        drawRoundRect(
                            brush = brush,
                            topLeft = Offset(i * (barW + gap), size.height - h),
                            size = Size(barW, h),
                            cornerRadius = radius,
                            alpha = if (active) 1f else 0.4f
                        )
                    }
                }
            }
    )
}

/** Thin progress line (2dp) with the accent gradient. */
@Composable
fun LabMeter(progress: Float, modifier: Modifier = Modifier, color: Color = SafeFrameColors.Violet) {
    Spacer(
        modifier
            .fillMaxWidth()
            .height(2.dp)
            .drawBehind {
                drawRect(SafeFrameColors.Line)
                drawLine(
                    Brush.horizontalGradient(listOf(color, SafeFrameColors.Cyan), endX = size.width),
                    Offset.Zero, Offset(size.width * progress.coerceIn(0f, 1f), 0f),
                    strokeWidth = size.height * 2f,
                    cap = StrokeCap.Butt
                )
            }
    )
}

/** Small uppercase tag chip used for actions/status inside cells. */
@Composable
fun LabTag(text: String, color: Color = SafeFrameColors.Cyan, modifier: Modifier = Modifier) {
    Text(
        text.uppercase(),
        style = SafeFrameTypography.Micro.copy(color = color, fontSize = 9.sp, letterSpacing = 0.16.em),
        maxLines = 1,
        modifier = modifier
            .clip(SafeFrameShapes.Pill)
            .border(1.dp, color.copy(alpha = 0.35f), SafeFrameShapes.Pill)
            .background(color.copy(alpha = 0.08f))
            .padding(horizontal = 8.dp, vertical = 3.dp)
    )
}

/** Selectable glass chip (log filters, segmented toggles); >= 48dp touch target. */
@Composable
fun LabChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    accent: Color = SafeFrameColors.Violet
) {
    Box(
        modifier = modifier
            .heightIn(min = 48.dp)
            .clickable(role = Role.Tab, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Text(
            label.uppercase(),
            style = SafeFrameTypography.Micro.copy(
                color = if (selected) SafeFrameColors.White else SafeFrameColors.Muted,
                letterSpacing = 0.12.em
            ),
            maxLines = 1,
            modifier = Modifier
                .clip(SafeFrameShapes.Pill)
                .background(if (selected) accent.copy(alpha = 0.22f) else SafeFrameColors.Glass)
                .border(1.dp, if (selected) accent.copy(alpha = 0.7f) else SafeFrameColors.Line, SafeFrameShapes.Pill)
                .padding(horizontal = 12.dp, vertical = 8.dp)
        )
    }
}

/**
 * Lab grid: hairline-bordered cells, [columns] per row (top/left border on the container,
 * right/bottom on each cell, like `.lab__grid`).
 */
@Composable
fun <T> LabGrid(
    items: List<T>,
    modifier: Modifier = Modifier,
    columns: Int = 2,
    cell: @Composable BoxScope.(index: Int, item: T) -> Unit
) {
    val line = SafeFrameColors.Line
    Column(
        modifier = modifier
            .fillMaxWidth()
            .drawBehind {
                drawLine(line, Offset.Zero, Offset(size.width, 0f), 1f)
                drawLine(line, Offset.Zero, Offset(0f, size.height), 1f)
            }
    ) {
        items.chunked(columns).forEachIndexed { rowIdx, rowItems ->
            Row(Modifier.fillMaxWidth().height(androidx.compose.foundation.layout.IntrinsicSize.Min)) {
                for (c in 0 until columns) {
                    val item = rowItems.getOrNull(c)
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .drawBehind {
                                drawRect(
                                    Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.02f), Color.Transparent))
                                )
                                drawLine(line, Offset(size.width - 0.5f, 0f), Offset(size.width - 0.5f, size.height), 1f)
                                drawLine(line, Offset(0f, size.height - 0.5f), Offset(size.width, size.height - 0.5f), 1f)
                            }
                            .padding(14.dp)
                    ) {
                        if (item != null) cell(rowIdx * columns + c, item)
                    }
                }
            }
        }
    }
}

/** Warning/notice banner: glass panel with accent edge, text and a compact action. */
@Composable
fun LabNotice(
    title: String,
    body: String,
    actionLabel: String,
    onAction: () -> Unit,
    accent: Color,
    icon: ImageVector,
    modifier: Modifier = Modifier
) {
    GlassPanel(
        modifier = modifier.fillMaxWidth(),
        borderColor = accent.copy(alpha = 0.35f),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.Top) {
            Box(
                Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .background(accent.copy(alpha = 0.14f))
                    .border(1.dp, accent.copy(alpha = 0.4f), CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Icon(icon, contentDescription = null, tint = accent, modifier = Modifier.size(18.dp))
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(title, style = SafeFrameTypography.TitleM.copy(fontSize = 14.sp))
                Text(body, style = SafeFrameTypography.Body.copy(fontSize = 12.sp, lineHeight = 18.sp))
            }
        }
        SlideButton(text = actionLabel, onClick = onAction, accent = accent, modifier = Modifier.widthIn(min = 160.dp))
    }
}
