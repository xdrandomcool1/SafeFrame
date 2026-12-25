package com.childsafety.engine.ui.parent

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.childsafety.engine.R
import com.childsafety.engine.ai.Explanation
import com.childsafety.engine.ai.MaskRules
import com.childsafety.engine.telemetry.DecisionLedger
import com.childsafety.engine.ui.components.EmptyState
import com.childsafety.engine.ui.components.Page
import com.childsafety.engine.ui.components.SecondaryButton
import com.childsafety.engine.ui.components.SectionHeader
import com.childsafety.engine.ui.components.StatTile
import com.childsafety.engine.ui.components.SurfaceCard
import com.childsafety.engine.ui.theme.Sf
import com.childsafety.engine.ui.theme.SfIcons
import com.childsafety.engine.ui.theme.SfPalette
import kotlinx.coroutines.delay

/** Squares on the wall: the last decisions of today, newest at the bottom right. */
private const val WALL_LIMIT = 512

/** Columns of the wall: dense enough to read as a wall, still a square per decision. */
private const val WALL_COLUMNS = 32

/** How often the screen re-reads the ledger while it is open. Static content, no animation. */
private const val REFRESH_MS = 3_000L

/**
 * 2.10.0 (competition): the Decision Ledger, the parent's wall of live decisions.
 *
 * Every square is one box the detector decided about today: coral when it was masked, a muted
 * hue for each reason it was not. The headline figures and the "why it said no" bars come from
 * the same counters, and one sentence says what the whole screen is for: none of it ever left
 * the phone ([DecisionLedger] has no upload path at all).
 *
 * No animation and no glow: the screen is read, never watched, so it cannot wake the screen
 * protection's change detector. The page is a plain [Page] with a static [Canvas] wall, so 512
 * squares cost one draw pass instead of 512 composables.
 */
@Composable
fun LedgerScreen(onClose: () -> Unit) {
    var tick by remember { mutableIntStateOf(0) }
    var confirmReset by remember { mutableStateOf(false) }

    // The detector keeps recording while this screen is open; a slow re-read keeps it honest
    // without animating anything.
    LaunchedEffect(Unit) {
        while (true) {
            delay(REFRESH_MS)
            tick++
        }
    }

    val totals = remember(tick) { DecisionLedger.totals() }
    val entries = remember(tick) { DecisionLedger.recent(WALL_LIMIT) }
    val histogram = remember(tick) { DecisionLedger.histogram() }
    val filled = remember(tick) { DecisionLedger.hasData() }

    Page(
        title = stringResource(R.string.ledger10_title),
        subtitle = stringResource(R.string.ledger10_subtitle),
        backLabel = stringResource(R.string.ledger10_back),
        onBack = onClose
    ) {
        // The number the stage line is about: how many times the phone decided today.
        SurfaceCard {
            Text(stringResource(R.string.ledger10_today), style = Sf.label, color = Sf.colors.secondary)
            Spacer(Modifier.height(6.dp))
            Text(
                totals.decisions.toString(),
                style = MaterialTheme.typography.displayMedium,
                color = Sf.colors.ink
            )
            Spacer(Modifier.height(2.dp))
            Text(
                stringResource(R.string.ledger10_headline_caption),
                style = MaterialTheme.typography.bodySmall,
                color = Sf.colors.secondary
            )
        }
        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            StatTile(stringResource(R.string.ledger10_stat_masked), totals.masked.toString(), Modifier.weight(1f))
            StatTile(stringResource(R.string.ledger10_stat_skipped), totals.skipped.toString(), Modifier.weight(1f))
        }
        Spacer(Modifier.height(8.dp))
        StatTile(stringResource(R.string.ledger10_stat_frames), totals.frames.toString(), Modifier.fillMaxWidth())

        // The privacy claim, where the numbers are: this is the one sentence that matters.
        Spacer(Modifier.height(16.dp))
        Text(
            stringResource(R.string.ledger10_privacy),
            style = MaterialTheme.typography.bodySmall,
            color = Sf.colors.muted
        )
        Spacer(Modifier.height(24.dp))

        if (!filled) {
            SurfaceCard(padding = PaddingValues(4.dp)) {
                EmptyState(
                    icon = SfIcons.Eye,
                    title = stringResource(R.string.ledger10_empty_title),
                    body = stringResource(R.string.ledger10_empty_body)
                )
            }
        } else {
            SectionHeader(stringResource(R.string.ledger10_wall_header))
            SurfaceCard(padding = PaddingValues(16.dp)) {
                Text(
                    stringResource(R.string.ledger10_wall_caption),
                    style = MaterialTheme.typography.bodySmall,
                    color = Sf.colors.muted
                )
                Spacer(Modifier.height(12.dp))
                LedgerWall(entries)
                Spacer(Modifier.height(16.dp))
                LedgerLegend(histogram)
            }

            Spacer(Modifier.height(24.dp))
            SectionHeader(stringResource(R.string.ledger10_hist_header))
            SurfaceCard(padding = PaddingValues(16.dp)) {
                Text(
                    stringResource(R.string.ledger10_hist_caption),
                    style = MaterialTheme.typography.bodySmall,
                    color = Sf.colors.muted
                )
                Spacer(Modifier.height(14.dp))
                LedgerHistogram(histogram)
            }

            Spacer(Modifier.height(20.dp))
            SecondaryButton(
                text = stringResource(R.string.ledger10_reset),
                onClick = { confirmReset = true },
                color = Sf.colors.secondary
            )
        }
    }

    if (confirmReset) {
        AlertDialog(
            onDismissRequest = { confirmReset = false },
            containerColor = SfPalette.Sheet,
            title = { Text(stringResource(R.string.ledger10_reset_title)) },
            text = { Text(stringResource(R.string.ledger10_reset_body)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmReset = false
                    DecisionLedger.reset()
                    tick++
                }) {
                    Text(stringResource(R.string.ledger10_reset_confirm), color = Sf.colors.serious)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmReset = false }) {
                    Text(stringResource(R.string.ledger10_reset_cancel), color = Sf.colors.secondary)
                }
            }
        )
    }
}

/**
 * The wall: one small square per decision, oldest first, newest last (bottom right). Drawn in a
 * single [Canvas] pass, so 512 squares stay smooth and nothing is recomposed per square.
 */
@Composable
private fun LedgerWall(entries: List<DecisionLedger.Entry>) {
    val gap = 2.dp
    val description = stringResource(R.string.ledger10_wall_a11y, entries.size)
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val columns = WALL_COLUMNS
        val cell = (maxWidth - gap * (columns - 1)) / columns
        val rows = maxOf(1, (entries.size + columns - 1) / columns)
        Canvas(
            Modifier
                .fillMaxWidth()
                .height(cell * rows + gap * (rows - 1))
                .semantics { contentDescription = description }
        ) {
            val gapPx = gap.toPx()
            val cellPx = cell.toPx()
            val corner = CornerRadius(cellPx * 0.22f)
            for (k in entries.indices) {
                val e = entries[k]
                val x = (k % columns) * (cellPx + gapPx)
                val y = (k / columns) * (cellPx + gapPx)
                drawRoundRect(
                    color = tokenColor(Explanation.decisionToken(e.decision)),
                    topLeft = Offset(x, y),
                    size = Size(cellPx, cellPx),
                    cornerRadius = corner
                )
            }
        }
    }
}

/** The legend: only the reasons that actually happened today, in token order (mask first). */
@Composable
private fun LedgerLegend(histogram: Map<String, Int>) {
    val present = Explanation.TOKENS.filter { (histogram[it] ?: 0) > 0 }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        present.chunked(2).forEach { pair ->
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                pair.forEach { token ->
                    Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                        Swatch(token)
                        Spacer(Modifier.width(6.dp))
                        Text(
                            ledgerTokenLabel(token),
                            style = MaterialTheme.typography.labelSmall,
                            color = Sf.colors.ink,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                if (pair.size == 1) Spacer(Modifier.weight(1f))
            }
        }
    }
}

/** "Why it said no": one row per reason, most frequent first, bar length proportional to count. */
@Composable
private fun LedgerHistogram(histogram: Map<String, Int>) {
    val rows = histogram.entries
        .filter { it.value > 0 }
        .sortedByDescending { it.value }
    val top = rows.firstOrNull()?.value ?: 0
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        rows.forEach { (token, count) ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Swatch(token)
                Spacer(Modifier.width(8.dp))
                Text(
                    ledgerTokenLabel(token),
                    style = MaterialTheme.typography.labelSmall,
                    color = Sf.colors.ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.width(104.dp)
                )
                Spacer(Modifier.width(8.dp))
                Box(
                    Modifier
                        .weight(1f)
                        .height(8.dp)
                        .clip(CircleShape)
                        .background(Sf.colors.raised)
                ) {
                    val fraction = if (top > 0) (count.toFloat() / top).coerceIn(0.04f, 1f) else 0f
                    Box(
                        Modifier
                            .fillMaxWidth(fraction)
                            .height(8.dp)
                            .clip(CircleShape)
                            .background(tokenColor(token))
                    )
                }
                Spacer(Modifier.width(8.dp))
                Text(
                    count.toString(),
                    style = MaterialTheme.typography.labelSmall,
                    color = Sf.colors.secondary,
                    textAlign = TextAlign.End,
                    modifier = Modifier.width(40.dp)
                )
            }
        }
    }
}

/** A token's colour square in the legend and the histogram. */
@Composable
private fun Swatch(token: String) {
    Box(
        Modifier
            .size(8.dp)
            .clip(RoundedCornerShape(2.dp))
            .background(tokenColor(token))
    )
}

/**
 * Colour per decision token: the mask is the one coral accent, every skip reason its own muted
 * hue. Muted on purpose — a wall of decisions is read, not lit up.
 */
private fun tokenColor(token: String): Color = when (token) {
    Explanation.decisionToken(MaskRules.MASK) -> SfPalette.Primary
    // "below" is the background hum of the detector: barely a colour at all.
    Explanation.decisionToken(MaskRules.BELOW) -> Color(0x1AFFFFFF)
    Explanation.decisionToken(MaskRules.SKIP_SKIN) -> Color(0xFF4F7F72)
    Explanation.decisionToken(MaskRules.SKIP_SIZE) -> Color(0xFF6B6F8A)
    Explanation.decisionToken(MaskRules.SKIP_UNCONFIRMED) -> Color(0xFF8A7A5C)
    Explanation.decisionToken(MaskRules.SKIP_SHAPE) -> Color(0xFF7A5C7E)
    Explanation.decisionToken(MaskRules.SKIP_HUGE) -> Color(0xFF8A5C5C)
    Explanation.decisionToken(MaskRules.SKIP_ASPECT) -> Color(0xFF5C6E8A)
    Explanation.decisionToken(MaskRules.SKIP_FLAT) -> Color(0xFF6E7A5C)
    Explanation.decisionToken(MaskRules.SKIP_EDGE) -> Color(0xFF5F7A8A)
    Explanation.decisionToken(MaskRules.SKIP_CHROME) -> Color(0xFF7A6A6A)
    Explanation.decisionToken(MaskRules.SKIP_SCALE) -> Color(0xFF5C8A7A)
    else -> Color(0x12FFFFFF)
}

/** The plain-language name of a token, in the phone's language. */
@Composable
private fun ledgerTokenLabel(token: String): String = when (token) {
    Explanation.decisionToken(MaskRules.MASK) -> stringResource(R.string.ledger10_token_mask)
    Explanation.decisionToken(MaskRules.BELOW) -> stringResource(R.string.ledger10_token_below)
    Explanation.decisionToken(MaskRules.SKIP_SKIN) -> stringResource(R.string.ledger10_token_skin)
    Explanation.decisionToken(MaskRules.SKIP_SIZE) -> stringResource(R.string.ledger10_token_size)
    Explanation.decisionToken(MaskRules.SKIP_UNCONFIRMED) -> stringResource(R.string.ledger10_token_wait)
    Explanation.decisionToken(MaskRules.SKIP_SHAPE) -> stringResource(R.string.ledger10_token_shape)
    Explanation.decisionToken(MaskRules.SKIP_HUGE) -> stringResource(R.string.ledger10_token_huge)
    Explanation.decisionToken(MaskRules.SKIP_ASPECT) -> stringResource(R.string.ledger10_token_aspect)
    Explanation.decisionToken(MaskRules.SKIP_FLAT) -> stringResource(R.string.ledger10_token_flat)
    Explanation.decisionToken(MaskRules.SKIP_EDGE) -> stringResource(R.string.ledger10_token_edge)
    Explanation.decisionToken(MaskRules.SKIP_CHROME) -> stringResource(R.string.ledger10_token_chrome)
    Explanation.decisionToken(MaskRules.SKIP_SCALE) -> stringResource(R.string.ledger10_token_scale)
    else -> token
}
