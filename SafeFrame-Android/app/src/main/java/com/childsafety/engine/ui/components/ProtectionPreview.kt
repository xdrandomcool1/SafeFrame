package com.childsafety.engine.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.childsafety.engine.ui.theme.Sf
import com.childsafety.engine.ui.theme.SfPalette

/**
 * What the screen protection does, shown instead of told: a small phone with a feed, two ordinary
 * photos and one covered by the black plate. Static and drawn in code (no image assets), so it is
 * cheap and stays sharp. [label] sits on the plate ("Takarva").
 */
@Composable
fun ProtectionPreview(label: String, description: String, modifier: Modifier = Modifier, width: Dp = 200.dp) {
    val frame = RoundedCornerShape(28.dp)
    Column(
        modifier
            .width(width)
            .clip(frame)
            .background(SfPalette.Deep)
            .border(1.dp, SfPalette.Ink.copy(alpha = 0.14f), frame)
            .padding(horizontal = 12.dp, vertical = 14.dp)
            .semantics { contentDescription = description },
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Speaker slit
        Box(Modifier.align(Alignment.CenterHorizontally).size(width = 40.dp, height = 4.dp).clip(CircleShape).background(SfPalette.Raised))
        Post { Photo(Scene.DUSK) }
        Post {
            Box(Modifier.fillMaxSize().background(SfPalette.Plate), contentAlignment = Alignment.Center) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Outlined.Shield, contentDescription = null, tint = PlateText, modifier = Modifier.size(12.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(label, style = Sf.figure.copy(fontSize = 10.sp, lineHeight = 12.sp), color = PlateText)
                }
            }
        }
        Post(short = true) { Photo(Scene.FIELD) }
    }
}

@Composable
private fun Post(short: Boolean = false, image: @Composable () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(14.dp).clip(CircleShape).background(SfPalette.Raised))
            Spacer(Modifier.width(6.dp))
            Box(Modifier.size(width = 56.dp, height = 6.dp).clip(CircleShape).background(SfPalette.Raised))
        }
        Box(
            Modifier
                .fillMaxWidth()
                .height(if (short) 44.dp else 72.dp)
                .clip(RoundedCornerShape(8.dp))
        ) { image() }
    }
}

/** Text on the black plate: light in both themes, since the plate is black in both. */
private val PlateText = Color(0xFFCBD5E1)

private enum class Scene { DUSK, FIELD }

/** A painted photo: sky, sun and hills in muted evening colours. */
@Composable
private fun Photo(scene: Scene) {
    Canvas(Modifier.fillMaxSize()) {
        val w = size.width
        val h = size.height
        when (scene) {
            Scene.DUSK -> {
                drawRect(Color(0xFF3A3550))
                drawRect(Color(0xFF6E5468), topLeft = Offset(0f, h * 0.35f))
                drawCircle(Color(0xFFE8A44A), radius = h * 0.16f, center = Offset(w * 0.68f, h * 0.52f))
                drawPath(Path().apply {
                    moveTo(0f, h * 0.70f); quadraticBezierTo(w * 0.25f, h * 0.52f, w * 0.52f, h * 0.68f)
                    quadraticBezierTo(w * 0.78f, h * 0.82f, w, h * 0.62f); lineTo(w, h); lineTo(0f, h); close()
                }, Color(0xFF2B2530))
            }
            Scene.FIELD -> {
                drawRect(Color(0xFF8DA3A6))
                drawPath(Path().apply {
                    moveTo(0f, h * 0.62f); quadraticBezierTo(w * 0.4f, h * 0.38f, w, h * 0.58f)
                    lineTo(w, h); lineTo(0f, h); close()
                }, Color(0xFF5E7A5B))
                drawPath(Path().apply {
                    moveTo(0f, h * 0.82f); quadraticBezierTo(w * 0.6f, h * 0.62f, w, h * 0.80f)
                    lineTo(w, h); lineTo(0f, h); close()
                }, Color(0xFF465E45))
            }
        }
    }
}

/** Caption under the preview, muted mono like other meta. */
@Composable
fun PreviewCaption(text: String, modifier: Modifier = Modifier) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = Sf.colors.muted, modifier = modifier)
}
