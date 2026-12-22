package com.childsafety.engine.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.childsafety.engine.ui.theme.Sf
import com.childsafety.engine.ui.theme.SfImages
import com.childsafety.engine.ui.theme.SfPalette
import com.childsafety.engine.ui.theme.SfSans
import com.childsafety.engine.ui.theme.rememberSfImage

/**
 * What the screen protection does, shown instead of told (2.16, the site's hero phone): a handset
 * with a two-column feed of sand-toned pictures, and the opaque plate sweeping across one of them
 * from the left with a line of light on its edge; then the SafeFrame shield and [label] settle on
 * it. Runs once (about 3.4 s from [startDelayMs]), then stands still; a tap replays it.
 *
 * The plate is opaque, as the real overlay is (GEMINI.md §7) — the site softens it into frosted
 * glass, the app does not. The feed tiles are the site's own drawings and photo crops.
 */
@Composable
fun ProtectionPreview(
    label: String,
    description: String,
    modifier: Modifier = Modifier,
    width: Dp = 184.dp,
    startDelayMs: Int = 700
) {
    val photo by rememberSfImage(SfImages.Img.FEED)
    val reduce = rememberReduceMotion()
    var replay by remember { mutableIntStateOf(0) }
    val clock = remember(replay) { Animatable(if (reduce) END else 0f) }
    LaunchedEffect(replay, reduce) {
        if (reduce) clock.snapTo(END)
        else clock.animateTo(END, tween(END.toInt(), delayMillis = if (replay == 0) startDelayMs else 150, easing = LinearEasing))
    }
    val measurer = rememberTextMeasurer()
    val labelStyle = TextStyle(fontFamily = SfSans, fontWeight = FontWeight.SemiBold, fontSize = 8.5.sp, letterSpacing = 0.12.sp, color = SfPalette.Ink)
    val brandStyle = TextStyle(fontFamily = SfSans, fontWeight = FontWeight.Bold, fontSize = 9.sp, letterSpacing = (-0.2).sp, color = SfPalette.PaperInk)
    val upper = eyebrowText(label)
    val interaction = remember { MutableInteractionSource() }
    PhoneMock(
        width,
        modifier
            .pressScale(interaction, 0.98f)
            .clickable(interaction, null, role = Role.Button) { replay++ }
            .semantics { contentDescription = description }
    ) {
        // The feed is still: its own layer, recorded once (and again when the photo arrives).
        val img = photo
        Canvas(
            Modifier
                .fillMaxSize()
                .graphicsLayer()
                .drawWithCache {
                    val layout = FeedLayout(size)
                    val brand = measurer.measure("SafeFrame", brandStyle)
                    val headShield = shieldPath(Size(layout.e * 0.95f, layout.e * 1.07f))
                    val clips = FeedTiles.map { (c, i) -> Path().apply { addRoundRect(RoundRect(layout.rect(c, i), CornerRadius(layout.e * 0.6f))) } }
                    onDrawBehind {
                        drawHeader(layout, brand, headShield)
                        drawFeed(layout, img, clips)
                    }
                }
        ) {}
        // The plate: the only part that moves, redrawn per frame for 3.4 s, with nothing allocated.
        Canvas(
            Modifier
                .fillMaxSize()
                .drawWithCache {
                    val layout = FeedLayout(size)
                    val text = measurer.measure(upper, labelStyle)
                    val shield = shieldPath(Size(layout.e * 1.7f, layout.e * 1.92f))
                    val plate = layout.rect(0, 0)
                    val e = layout.e
                    val glow = Brush.radialGradient(listOf(Color(0xFFFFECC8).copy(alpha = 0.55f), Color.Transparent), center = Offset(0f, plate.center.y), radius = e * 1.6f)
                    val line = Brush.verticalGradient(listOf(Color.Transparent, Color(0xFFFFF4DE).copy(alpha = 0.95f), Color.Transparent), startY = plate.top - e * 0.2f, endY = plate.bottom + e * 0.2f)
                    onDrawBehind { drawPlate(layout, plate, clock.value, shield, text, glow, line) }
                }
        ) {}
    }
}

private const val END = 3_400f
private val ScreenColor = Color(0xFFF6F3EA)
/** Within the clock: the sweep (site: 900 ms at 1.9 s after load; here from 0), the shield after it. */
private const val SWEEP_AT = 0f
private const val SWEEP_MS = 950f
private const val SHIELD_AT = 820f
private const val SHIELD_MS = 620f

/** Fractions of the screen as the site lays it out (`em` = width / 12.46). */
private class FeedLayout(val size: Size) {
    val e = size.width / 12.46f
    val pad = e * 0.6f
    val gap = e * 0.42f
    val col = (size.width - pad * 2 - gap) / 2
    val top = e * 4.6f
    val x0 = pad
    val x1 = pad + col + gap
    /** Column 0: masked (100/112), photo tall, page, landscape tall. Column 1: tree, books, open book, photo tall, photo. */
    val c0 = floatArrayOf(1.12f, 1.18f, 0.72f, 1.18f)
    val c1 = floatArrayOf(0.74f, 0.70f, 0.70f, 1.18f, 0.72f)
    fun rect(column: Int, i: Int): Rect {
        val ratios = if (column == 0) c0 else c1
        var y = top
        for (k in 0 until i) y += col * ratios[k] + gap
        val x = if (column == 0) x0 else x1
        return Rect(x, y, x + col, y + col * ratios[i])
    }
}

private fun DrawScope.drawHeader(l: FeedLayout, brand: androidx.compose.ui.text.TextLayoutResult, shield: Path) {
    val y = l.e * 2.55f
    translate(l.pad + l.e * 0.1f, y) { drawPath(shield, SfPalette.PaperInk) }
    drawText(brand, topLeft = Offset(l.pad + l.e * 1.35f, y + l.e * 0.53f - brand.size.height / 2f))
    // "Protection on": a sage lamp in a soft pill, no words (the label belongs to the app's own UI).
    val pw = l.e * 2.2f
    val ph = l.e * 0.95f
    val px = size.width - l.pad - pw
    drawRoundRect(SfPalette.Sage.copy(alpha = 0.16f), Offset(px, y + l.e * 0.05f), Size(pw, ph), CornerRadius(ph / 2))
    drawCircle(SfPalette.Sage, ph * 0.2f, Offset(px + ph * 0.5f, y + l.e * 0.05f + ph / 2))
    drawRoundRect(SfPalette.Sage.copy(alpha = 0.45f), Offset(px + ph * 0.85f, y + l.e * 0.05f + ph * 0.42f), Size(pw - ph * 1.25f, ph * 0.16f), CornerRadius(ph))
}

private val FeedTiles = listOf(
    0 to 0, 0 to 1, 0 to 2, 0 to 3,
    1 to 0, 1 to 1, 1 to 2, 1 to 3, 1 to 4
)

private fun DrawScope.drawFeed(l: FeedLayout, photo: ImageBitmap?, clips: List<Path>) {
    FeedTiles.forEachIndexed { n, (c, i) ->
        val rect = l.rect(c, i)
        if (rect.top > size.height) return@forEachIndexed
        clipPath(clips[n]) {
            drawRect(SfPalette.Sand2, rect.topLeft, rect.size)
            when {
                c == 0 && i == 0 -> sceneMasked(rect)
                c == 0 && i == 1 -> photo(rect, photo, 0.22f, 0.60f)
                c == 0 && i == 2 -> sceneJournal(rect)
                c == 0 && i == 3 -> sceneHills(rect)
                c == 1 && i == 0 -> sceneTree(rect)
                c == 1 && i == 1 -> sceneBooks(rect)
                c == 1 && i == 2 -> sceneOpenBook(rect)
                c == 1 && i == 3 -> photo(rect, photo, 0.88f, 0.20f)
                else -> photo(rect, photo, 0.40f, 0.95f)
            }
        }
    }
    // The feed runs under the home bar: fade its end into the screen colour (drawn once, cached layer).
    drawRect(
        Brush.verticalGradient(listOf(Color.Transparent, ScreenColor), startY = size.height - l.e * 3f, endY = size.height - l.e * 0.6f),
        Offset(0f, size.height - l.e * 3f), Size(size.width, l.e * 3f)
    )
}

/** The plate sweeping over tile 0/0, its lit edge, then the shield and the label. */
private fun DrawScope.drawPlate(
    l: FeedLayout,
    rect: Rect,
    t: Float,
    shield: Path,
    label: androidx.compose.ui.text.TextLayoutResult,
    glow: Brush,
    line: Brush
) {
    val s = ((t - SWEEP_AT) / SWEEP_MS).coerceIn(0f, 1f)
    if (s <= 0f) return
    val p = EaseInOut.transform(s)
    val r = CornerRadius(l.e * 0.6f)
    val w = rect.width * p
    drawRoundRect(Color(0xFF0B0F0C), rect.topLeft, Size(w, rect.height), if (p > 0.98f) r else CornerRadius(minOf(r.x, w / 2)))
    if (p > 0.98f) drawRoundRect(SfPalette.Ink.copy(alpha = 0.22f), rect.topLeft, rect.size, r, style = Stroke(l.e * 0.06f))
    // The line of light on the plate's edge, bright mid-sweep, gone at the end.
    val edge = (1f - kotlin.math.abs(s * 2f - 1f)).coerceIn(0f, 1f)
    if (edge > 0f) {
        val x = rect.left + w
        translate(left = x) {
            drawRect(glow, Offset(-l.e * 1.6f, rect.top - l.e * 0.2f), Size(l.e * 3.2f, rect.height + l.e * 0.4f), alpha = edge)
        }
        drawLine(
            line, Offset(x, rect.top - l.e * 0.2f), Offset(x, rect.bottom + l.e * 0.2f),
            strokeWidth = l.e * 0.16f, cap = StrokeCap.Round, alpha = edge
        )
    }
    // The shield pops in (site `.a-shield`: scale .6 → 1), the label fades in under it.
    val k = ((t - SHIELD_AT) / SHIELD_MS).coerceIn(0f, 1f)
    if (k > 0f) {
        val e = EaseOutExpo.transform(k)
        val sw = l.e * 1.7f
        val sh = l.e * 1.92f
        val cx = rect.center.x
        val cy = rect.center.y - l.e * 0.55f
        scale(0.6f + 0.4f * e, Offset(cx, cy)) {
            translate(cx - sw / 2, cy - sh / 2) { drawPath(shield, SfPalette.Ink.copy(alpha = e)) }
        }
        drawText(label, topLeft = Offset(cx - label.size.width / 2f, cy + sh / 2 + l.e * 0.45f), alpha = EaseSoft.transform(k))
    }
}

// --- the site's feed pictures, in its 100-unit viewBoxes ---

private inline fun DrawScope.inBox(rect: Rect, vh: Float, block: DrawScope.(k: Float) -> Unit) {
    // preserveAspectRatio slice: fill the tile, centred.
    val k = maxOf(rect.width / 100f, rect.height / vh)
    translate(rect.left + (rect.width - 100f * k) / 2, rect.top + (rect.height - vh * k) / 2) { block(k) }
}

private fun DrawScope.sceneMasked(r: Rect) = inBox(r, 120f) { k ->
    drawRect(Color(0xFFE9DFCF), size = Size(100 * k, 120 * k))
    drawCircle(Color(0xFFC9A27F), 30 * k, Offset(30 * k, 40 * k))
    drawCircle(Color(0xFF8FA07C), 34 * k, Offset(72 * k, 78 * k))
    drawCircle(Color(0xFFD8B896), 18 * k, Offset(58 * k, 30 * k))
    drawCircle(Color(0xFFB58A68), 22 * k, Offset(22 * k, 96 * k))
}

private fun DrawScope.sceneJournal(r: Rect) = inBox(r, 70f) { k ->
    drawRect(Color(0xFFCDBFA9), size = Size(100 * k, 70 * k))
    rotate(-8f, Offset(50 * k, 35 * k)) {
        drawRoundRect(Color(0xFFF1ECE0), Offset(20 * k, 12 * k), Size(60 * k, 44 * k), CornerRadius(2 * k))
        drawLine(Color(0xFFD9CDB8), Offset(50 * k, 12 * k), Offset(50 * k, 56 * k), k)
        val line = Color(0xFFCBBFA9)
        drawLine(line, Offset(27 * k, 24 * k), Offset(44 * k, 24 * k), 1.5f * k)
        drawLine(line, Offset(27 * k, 30 * k), Offset(42 * k, 30 * k), 1.5f * k)
        drawLine(line, Offset(56 * k, 24 * k), Offset(73 * k, 24 * k), 1.5f * k)
        drawLine(line, Offset(56 * k, 30 * k), Offset(69 * k, 30 * k), 1.5f * k)
        drawLine(line, Offset(56 * k, 36 * k), Offset(72 * k, 36 * k), 1.5f * k)
    }
    drawLine(SfPalette.Sage, Offset(64 * k, 60 * k), Offset(86 * k, 46 * k), 3 * k, StrokeCap.Round)
}

private fun DrawScope.sceneHills(r: Rect) = inBox(r, 118f) { k ->
    drawRect(Color(0xFFE4E6DD), size = Size(100 * k, 118 * k))
    drawCircle(Color(0xFFEFE2C6), 12 * k, Offset(72 * k, 30 * k))
    drawPath(Path().apply {
        moveTo(0f, 78 * k); quadraticBezierTo(30 * k, 60 * k, 58 * k, 72 * k); quadraticBezierTo(86 * k, 84 * k, 100 * k, 66 * k)
        lineTo(100 * k, 118 * k); lineTo(0f, 118 * k); close()
    }, Color(0xFF9AA889))
    drawPath(Path().apply {
        moveTo(0f, 96 * k); quadraticBezierTo(44 * k, 82 * k, 100 * k, 92 * k); lineTo(100 * k, 118 * k); lineTo(0f, 118 * k); close()
    }, SfPalette.Sage)
}

private fun DrawScope.sceneTree(r: Rect) = inBox(r, 74f) { k ->
    drawRect(Color(0xFFE9E8DF), size = Size(100 * k, 74 * k))
    drawPath(Path().apply { moveTo(0f, 54 * k); quadraticBezierTo(50 * k, 44 * k, 100 * k, 52 * k); lineTo(100 * k, 74 * k); lineTo(0f, 74 * k); close() }, Color(0xFF93A275))
    drawPath(Path().apply { moveTo(0f, 62 * k); quadraticBezierTo(50 * k, 56 * k, 100 * k, 62 * k); lineTo(100 * k, 74 * k); lineTo(0f, 74 * k); close() }, Color(0xFF7B8D60))
    drawRect(Color(0xFF4B4637), Offset(58 * k, 34 * k), Size(3 * k, 18 * k))
    drawOval(Color(0xFF58694A), Offset(43 * k, 19 * k), Size(34 * k, 22 * k))
    drawOval(Color(0xFF4C5C40), Offset(42 * k, 27 * k), Size(18 * k, 14 * k))
}

private fun DrawScope.sceneBooks(r: Rect) = inBox(r, 70f) { k ->
    drawRect(Color(0xFFEBE4D6), size = Size(100 * k, 70 * k))
    drawRoundRect(Color(0xFFB89C79), Offset(18 * k, 46 * k), Size(66 * k, 10 * k), CornerRadius(2 * k))
    drawRoundRect(Color(0xFF7E8F6A), Offset(24 * k, 36 * k), Size(58 * k, 10 * k), CornerRadius(2 * k))
    drawRoundRect(Color(0xFFD6C3A5), Offset(20 * k, 27 * k), Size(62 * k, 9 * k), CornerRadius(2 * k))
    drawLine(Color(0xFFEFE6D6), Offset(26 * k, 31 * k), Offset(66 * k, 31 * k), 1.4f * k)
}

private fun DrawScope.sceneOpenBook(r: Rect) = inBox(r, 70f) { k ->
    drawRect(Color(0xFFDED3C0), size = Size(100 * k, 70 * k))
    drawPath(Path().apply { moveTo(50 * k, 20 * k); quadraticBezierTo(32 * k, 13 * k, 14 * k, 18 * k); lineTo(14 * k, 54 * k); quadraticBezierTo(32 * k, 50 * k, 50 * k, 56 * k); close() }, Color(0xFFF6F1E5))
    drawPath(Path().apply { moveTo(50 * k, 20 * k); quadraticBezierTo(68 * k, 13 * k, 86 * k, 18 * k); lineTo(86 * k, 54 * k); quadraticBezierTo(68 * k, 50 * k, 50 * k, 56 * k); close() }, Color(0xFFEFE8D9))
    val line = Color(0xFFCFC3AE)
    for (y in intArrayOf(26, 32, 38)) drawLine(line, Offset(20 * k, y * k), Offset(44 * k, (y + 1) * k), 1.2f * k)
    for (y in intArrayOf(27, 33)) drawLine(line, Offset(56 * k, y * k), Offset(80 * k, (y - 1) * k), 1.2f * k)
}

/**
 * object-fit: cover — the source length (in image pixels) of an [iw]×[ih] image shown in an
 * [rw]×[rh] box, on the [horizontal] axis. Never larger than the image, 0 for empty or invalid sizes.
 */
internal fun coverSourceLength(iw: Float, ih: Float, rw: Float, rh: Float, horizontal: Boolean): Float {
    if (!(iw > 0f && ih > 0f && rw > 0f && rh > 0f)) return 0f
    val k = maxOf(rw / iw, rh / ih)
    return if (horizontal) (rw / k).coerceAtMost(iw) else (rh / k).coerceAtMost(ih)
}

/** Where a [cropLen] window starts in an [imageLen] image at position [pos] (0..1); never outside it. */
internal fun coverOffset(imageLen: Float, cropLen: Float, pos: Float): Float {
    val room = (imageLen - cropLen).coerceAtLeast(0f)
    return (room * pos).coerceIn(0f, room)
}

/** A crop of the site's feed photo (object-fit: cover at [px], [py]). */
private fun DrawScope.photo(rect: Rect, img: ImageBitmap?, px: Float, py: Float) {
    if (img == null) return
    val iw = img.width.toFloat()
    val ih = img.height.toFloat()
    // 2.16.1: the crop is clamped to the image. In 2.16.0, `rect.width / (rect.width / iw)` could
    // come out one float step larger than iw for some tile sizes (they follow the screen size), and
    // `coerceIn(0f, iw - sw)` then threw "Cannot coerce value to an empty range" while drawing.
    val sw = coverSourceLength(iw, ih, rect.width, rect.height, horizontal = true)
    val sh = coverSourceLength(iw, ih, rect.width, rect.height, horizontal = false)
    if (sw <= 0f || sh <= 0f || rect.width < 1f || rect.height < 1f) return
    val sx = coverOffset(iw, sw, px)
    val sy = coverOffset(ih, sh, py)
    drawImage(
        img,
        srcOffset = IntOffset(sx.toInt(), sy.toInt()),
        srcSize = IntSize(sw.toInt().coerceAtLeast(1), sh.toInt().coerceAtLeast(1)),
        dstOffset = IntOffset(rect.left.toInt(), rect.top.toInt()),
        dstSize = IntSize(rect.width.toInt(), rect.height.toInt()),
        filterQuality = FilterQuality.Medium
    )
}

/** Caption under the preview, muted like other meta. */
@Composable
fun PreviewCaption(text: String, modifier: Modifier = Modifier) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = Sf.colors.muted, modifier = modifier)
}

/**
 * 4.0.8: "Mit takart ma?" — the one-tap demo sheet behind the coveredToday counter on both
 * the child's and the parent's "Ma" screen. Shows the [ProtectionPreview] plate-sweep animation
 * (one-shot, ~3.4 s, tap to replay; final state under reduced motion) with a plain explanation.
 *
 * The animation follows the design-system motion rule (AGENTS.md rule 8): nothing loops, the
 * sweep settles within a few seconds, and "Remove animations" / battery saver shows the final
 * state at once (handled inside [ProtectionPreview] via [rememberReduceMotion]).
 *
 * No-shame tone: it says what the protection did (covered N items), never what was under the
 * plate and never that the child did anything wrong.
 */
@Composable
fun CoveredTodayDemoSheet(coveredCount: Int, onDismiss: () -> Unit) {
    com.childsafety.engine.ui.child.GlassSheet(onDismiss) {
        Text(
            stringResource(com.childsafety.engine.R.string.child28_covered_demo_title),
            style = MaterialTheme.typography.headlineSmall,
            color = Sf.colors.ink,
            modifier = Modifier.semantics { heading() }
        )
        Spacer(Modifier.height(8.dp))
        Text(
            if (coveredCount > 0) {
                stringResource(com.childsafety.engine.R.string.child28_covered_demo_body, coveredCount)
            } else {
                stringResource(com.childsafety.engine.R.string.child28_covered_demo_body_zero)
            },
            style = MaterialTheme.typography.bodyLarge,
            color = Sf.colors.secondary,
            softWrap = true
        )
        Spacer(Modifier.height(20.dp))
        // The preview centres itself; a tap replays the one-shot sweep.
        ProtectionPreview(
            label = stringResource(com.childsafety.engine.R.string.child28_covered_demo_title),
            description = stringResource(com.childsafety.engine.R.string.child28_covered_demo_a11y),
            modifier = Modifier.align(Alignment.CenterHorizontally),
            width = 220.dp
        )
        Spacer(Modifier.height(12.dp))
        Text(
            stringResource(com.childsafety.engine.R.string.child28_covered_demo_hint),
            style = MaterialTheme.typography.bodySmall,
            color = Sf.colors.muted,
            modifier = Modifier.align(Alignment.CenterHorizontally)
        )
        Spacer(Modifier.height(12.dp))
        // The promise that stood under the row on "Ma": only the number, never what was covered.
        Text(
            stringResource(com.childsafety.engine.R.string.child28_covered_sub),
            style = MaterialTheme.typography.bodyMedium,
            color = Sf.colors.secondary
        )
    }
}
