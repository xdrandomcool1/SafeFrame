package com.childsafety.engine.ui.theme

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.dp

/**
 * A surface from the ramp with a hairline. Depth comes from the surface step, never from a
 * gradient, glow or shadow: [raised] for icon wells, inputs and the selected state.
 */
fun Modifier.surface(shape: Shape, raised: Boolean = false): Modifier = this
    .clip(shape)
    .background(if (raised) SfPalette.Raised else SfPalette.Card, shape)
    .border(1.dp, SfPalette.Hairline, shape)

/** The page background: one flat colour, drawn once. */
fun Modifier.screenBackground(): Modifier = background(SfPalette.Page)

@Composable
fun ScreenBackground(modifier: Modifier = Modifier, content: @Composable BoxScope.() -> Unit) {
    Box(modifier.fillMaxSize().screenBackground(), content = content)
}
