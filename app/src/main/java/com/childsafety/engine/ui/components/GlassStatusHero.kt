package com.childsafety.engine.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.childsafety.engine.ui.theme.GlassCard
import com.childsafety.engine.ui.theme.Glassmorphism

@Composable
fun GlassStatusHero(
    isServiceRunning: Boolean,
    onToggleClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val activeGlowColor by animateColorAsState(
        targetValue = if (isServiceRunning) Color(0xFF10B981) else Color(0xFF6366F1),
        animationSpec = tween(500),
        label = "heroGlow"
    )

    Column(
        modifier = modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(22.dp)
    ) {
        // 1. Frosted Glass Luminous Disc
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(190.dp)
                .clip(CircleShape)
                .clickable { onToggleClick() }
        ) {
            // Ambient glow behind glass disc
            Box(
                modifier = Modifier
                    .size(150.dp)
                    .background(
                        Brush.radialGradient(
                            colors = listOf(
                                activeGlowColor.copy(alpha = 0.35f),
                                Color.Transparent
                            )
                        )
                    )
            )

            // Outer glass rim
            Box(
                modifier = Modifier
                    .size(190.dp)
                    .clip(CircleShape)
                    .border(
                        1.dp,
                        Brush.linearGradient(
                            colors = listOf(
                                Color.White.copy(alpha = 0.30f),
                                Color.White.copy(alpha = 0.05f),
                                Color.White.copy(alpha = 0.15f)
                            )
                        ),
                        CircleShape
                    )
            )

            // Frosted Translucent Core
            Box(
                modifier = Modifier
                    .size(150.dp)
                    .clip(CircleShape)
                    .background(
                        Brush.linearGradient(
                            listOf(
                                Color.White.copy(alpha = 0.14f),
                                Color(0xFF141926).copy(alpha = 0.85f)
                            )
                        )
                    )
                    .border(
                        1.5.dp,
                        Brush.linearGradient(
                            listOf(
                                Color.White.copy(alpha = 0.50f),
                                activeGlowColor.copy(alpha = 0.30f),
                                Color.White.copy(alpha = 0.10f)
                            )
                        ),
                        CircleShape
                    ),
                contentAlignment = Alignment.Center
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    Icon(
                        imageVector = if (isServiceRunning) Icons.Default.Shield else Icons.Default.PowerSettingsNew,
                        contentDescription = "Status",
                        tint = if (isServiceRunning) Color(0xFF34D399) else Color(0xFF94A3B8),
                        modifier = Modifier.size(46.dp)
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = if (isServiceRunning) "VÉDETT" else "SZÜNETEL",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 2.sp,
                        color = if (isServiceRunning) Color(0xFF34D399) else Color(0xFF94A3B8)
                    )
                }
            }
        }

        // 2. Translucent Frosted Glass Text Panel
        GlassCard(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(24.dp)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(20.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    text = if (isServiceRunning) "A kijelző védett" else "A védelem kikapcsolva",
                    fontSize = 20.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = Color.White
                )
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = if (isServiceRunning)
                        "Minden vizuális tartalom közvetlenül az eszközön kerül ellenőrzésre. Semmilyen adat nem kerül ki a felhőbe."
                    else
                        "A telefon jelenleg nincs védve a veszélyes, felnőtt vagy erőszakos képektől.",
                    fontSize = 13.sp,
                    color = Color(0xFF94A3B8),
                    textAlign = TextAlign.Center,
                    lineHeight = 18.sp
                )
            }
        }

        // 3. Tactile Frosted Glass Action Capsule
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(62.dp)
                .clip(RoundedCornerShape(32.dp))
                .background(
                    if (isServiceRunning)
                        Brush.linearGradient(
                            listOf(
                                Color(0xFF7F1D1D).copy(alpha = 0.50f),
                                Color(0xFF221115).copy(alpha = 0.70f)
                            )
                        )
                    else
                        Brush.linearGradient(
                            listOf(
                                Color(0xFF4F46E5).copy(alpha = 0.85f),
                                Color(0xFF312E81).copy(alpha = 0.90f)
                            )
                        )
                )
                .border(
                    1.dp,
                    if (isServiceRunning) Glassmorphism.GlassBorderDanger else Glassmorphism.GlassBorderActive,
                    RoundedCornerShape(32.dp)
                )
                .clickable { onToggleClick() },
            contentAlignment = Alignment.Center
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center
            ) {
                Icon(
                    imageVector = if (isServiceRunning) Icons.Default.Lock else Icons.Default.Check,
                    contentDescription = null,
                    tint = if (isServiceRunning) Color(0xFFFCA5A5) else Color.White,
                    modifier = Modifier.size(20.dp)
                )
                Spacer(modifier = Modifier.width(10.dp))
                Text(
                    text = if (isServiceRunning) "Védelem leállítása (Szülői PIN)" else "Védelem bekapcsolása",
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = if (isServiceRunning) Color(0xFFFCA5A5) else Color.White
                )
            }
        }
    }
}
