package com.childsafety.engine.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowLeft
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.childsafety.engine.R
import com.childsafety.engine.ui.theme.Sf
import com.childsafety.engine.ui.theme.SfPalette
import com.childsafety.engine.ui.theme.edgeFade

/**
 * One step of the first-run flow, the same frame from the role choice to the family rules: a big
 * left-aligned headline, one short sentence, the step's content, and the actions docked at the
 * bottom ([bottom], usually one [PrimaryButton] and at most one quiet way out). The title rises in
 * word by word, the blocks follow and the actions come last; one shot, still under reduced motion.
 *
 * [statusBar] is false only when a [SetupProgress] above the page already took the status bar.
 */
@Composable
fun SetupPage(
    title: String,
    modifier: Modifier = Modifier,
    body: String? = null,
    statusBar: Boolean = true,
    footnote: String? = null,
    top: (@Composable ColumnScope.() -> Unit)? = null,
    bottom: (@Composable ColumnScope.() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit = {}
) {
    val entrance = rememberEntranceClock(title)
    CompositionLocalProvider(LocalEntrance provides entrance) {
        Column(modifier.fillMaxSize().then(if (statusBar) Modifier.statusBarsPadding() else Modifier).imePadding()) {
            Column(
                Modifier.weight(1f).edgeFade(top = false, bottom = 24.dp).verticalScroll(rememberScrollState())
                    .padding(horizontal = Sf.gutter).widthIn(max = 640.dp).align(Alignment.CenterHorizontally)
            ) {
                Spacer(Modifier.height(24.dp))
                top?.invoke(this)
                RevealHeadline(
                    title,
                    style = MaterialTheme.typography.displaySmall.copy(fontSize = 34.sp, lineHeight = 37.sp),
                    color = Sf.colors.ink
                )
                if (body != null) {
                    Spacer(Modifier.height(12.dp))
                    Text(body, style = MaterialTheme.typography.bodyLarge, color = Sf.colors.secondary, modifier = Modifier.entrance(extraDelayMs = 160f))
                }
                Spacer(Modifier.height(24.dp))
                content()
                Spacer(Modifier.height(24.dp))
            }
            if (bottom != null || footnote != null) {
                BottomActions(Modifier.align(Alignment.CenterHorizontally).entrance(extraDelayMs = 260f, distance = 12f)) {
                    bottom?.invoke(this)
                    if (footnote != null) {
                        Text(
                            footnote, style = MaterialTheme.typography.bodySmall, color = Sf.colors.secondary, textAlign = TextAlign.Center,
                            modifier = Modifier.fillMaxWidth().padding(top = 2.dp)
                        )
                    }
                }
            }
        }
    }
}

/** Back arrow and the step segments above a [SetupPage]; [index] counts from 1. */
@Composable
fun SetupProgress(index: Int, count: Int, onBack: (() -> Unit)?) {
    Row(
        // Without a way back the segments start at the page's own margin.
        Modifier.fillMaxWidth().statusBarsPadding().heightIn(min = 56.dp).padding(start = if (onBack != null) 8.dp else Sf.gutter, end = Sf.gutter, top = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (onBack != null) {
            val backLabel = stringResource(R.string.onb2_back)
            Box(
                Modifier.size(48.dp).clip(CircleShape).clickable(role = Role.Button, onClick = onBack)
                    .semantics { contentDescription = backLabel },
                contentAlignment = Alignment.Center
            ) {
                Icon(Icons.AutoMirrored.Outlined.KeyboardArrowLeft, null, tint = Sf.colors.ink, modifier = Modifier.size(24.dp))
            }
            Spacer(Modifier.width(4.dp))
        }
        val stepLabel = stringResource(R.string.onb2_step_of, index, count)
        Row(Modifier.weight(1f).semantics { contentDescription = stepLabel }, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            repeat(count) { i ->
                val filled by animateFloatAsState(if (i < index) 1f else 0f, tween(400), label = "seg")
                Box(Modifier.weight(1f).height(4.dp).clip(CircleShape).background(SfPalette.Raised)) {
                    Box(Modifier.fillMaxWidth(filled).height(4.dp).clip(CircleShape).background(SfPalette.Primary))
                }
            }
        }
    }
}

/** A plain fact in a list: a glyph and one sentence, no icon well. Follow with [FactDivider]. */
@Composable
fun FactRow(icon: ImageVector, text: String, tint: Color = Sf.colors.secondary) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = Sf.rowPadding, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(22.dp))
        Spacer(Modifier.width(14.dp))
        Text(text, style = MaterialTheme.typography.bodyLarge, color = Sf.colors.ink)
    }
}

/** The hairline between two [FactRow]s, starting where their text starts. */
@Composable
fun FactDivider() {
    androidx.compose.material3.HorizontalDivider(
        modifier = Modifier.padding(start = 52.dp, end = Sf.rowPadding), thickness = 1.dp, color = Sf.colors.separator
    )
}
