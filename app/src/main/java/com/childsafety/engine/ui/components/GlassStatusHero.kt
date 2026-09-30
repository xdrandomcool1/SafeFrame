package com.childsafety.engine.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.childsafety.engine.ui.theme.GlassCard
import com.childsafety.engine.ui.theme.Glassmorphism

/**
 * Gorgeous Hero Status Centerpiece.
 * Features animated cyber radar pulse rings, glowing obsidian shield core,
 * high-contrast typography, and an energetic luminous action capsule.
 */
@Composable
fun GlassStatusHero(
    isServiceRunning: Boolean,
    onToggleClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val activeGlowColor by animateColorAsState(
        targetValue = if (isServiceRunning) Glassmorphism.CyberLime else Color(0xFF6366F1),
        animationSpec = tween(500),
        label = "heroGlow"
    )

    // Pulsating Radar Waves when protection is active
    val infiniteTransition = rememberInfiniteTransition(label = "radarPulse")
    val wave1Scale by infiniteTransition.animateFloat(
        initialValue = 1.0f,
        targetValue = 1.35f,
        animationSpec = infiniteRepeatable(
            animation = tween(2200, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "wave1Scale"
    )
    val wave1Alpha by infiniteTransition.animateFloat(
        initialValue = 0.45f,
        targetValue = 0.0f,
        animationSpec = infiniteRepeatable(
            animation = tween(2200, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "wave1Alpha"
    )

    val wave2Scale by infiniteTransition.animateFloat(
        initialValue = 1.0f,
        targetValue = 1.6f,
        animationSpec = infiniteRepeatable(
            animation = tween(2200, delayMillis = 600, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "wave2Scale"
    )
    val wave2Alpha by infiniteTransition.animateFloat(
        initialValue = 0.30f,
        targetValue = 0.0f,
        animationSpec = infiniteRepeatable(
            animation = tween(2200, delayMillis = 600, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "wave2Alpha"
    )

    Column(
        modifier = modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(20.dp)
    ) {
        // Tag Pill: "ON-DEVICE NEURAL SHIELD" (Inspired by Hero.tsx "Performance Optimized" tag)
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(20.dp))
                .background(
                    if (isServiceRunning) Glassmorphism.CyberLime.copy(alpha = 0.08f)
                    else Color.White.copy(alpha = 0.05f)
                )
                .border(
                    1.dp,
                    if (isServiceRunning) Glassmorphism.CyberLime.copy(alpha = 0.35f)
                    else Color.White.copy(alpha = 0.15f),
                    RoundedCornerShape(20.dp)
                )
                .padding(horizontal = 14.dp, vertical = 6.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Bolt,
                    contentDescription = null,
                    tint = if (isServiceRunning) Glassmorphism.CyberLime else Color(0xFF94A3B8),
                    modifier = Modifier.size(14.dp)
                )
                Text(
                    text = if (isServiceRunning) "ON-DEVICE AI AKTÍV" else "AI VÉDELEM KÉSZENLÉTBEN",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.2.sp,
                    color = if (isServiceRunning) Glassmorphism.CyberLime else Color(0xFF94A3B8)
                )
            }
        }

        // 1. Radar Scanning Luminous Shield Disc
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(200.dp)
                .clickable { onToggleClick() }
        ) {
            if (isServiceRunning) {
                // Expanding Radar Wave 2
                Box(
                    modifier = Modifier
                        .size(190.dp)
                        .scale(wave2Scale)
                        .clip(CircleShape)
                        .border(1.5.dp, Glassmorphism.CyberLime.copy(alpha = wave2Alpha), CircleShape)
                )
                // Expanding Radar Wave 1
                Box(
                    modifier = Modifier
                        .size(190.dp)
                        .scale(wave1Scale)
                        .clip(CircleShape)
                        .border(1.5.dp, Glassmorphism.CyberLime.copy(alpha = wave1Alpha), CircleShape)
                )
            }

            // Ambient Halo behind core disc
            Box(
                modifier = Modifier
                    .size(160.dp)
                    .background(
                        Brush.radialGradient(
                            colors = listOf(
                                activeGlowColor.copy(alpha = if (isServiceRunning) 0.40f else 0.20f),
                                Color.Transparent
                            )
                        )
                    )
            )

            // Outer Specular Rim
            Box(
                modifier = Modifier
                    .size(180.dp)
                    .clip(CircleShape)
                    .background(Glassmorphism.ObsidianElevated.copy(alpha = 0.5f))
                    .border(
                        1.5.dp,
                        if (isServiceRunning) Glassmorphism.GlassBorderActive else Glassmorphism.GlassBorderSpecular,
                        CircleShape
                    )
            )

            // Frosted Obsidian Core Disc
            Box(
                modifier = Modifier
                    .size(146.dp)
                    .clip(CircleShape)
                    .background(
                        Brush.linearGradient(
                            listOf(
                                Color(0xFF131B2E).copy(alpha = 0.90f),
                                Glassmorphism.ObsidianBg.copy(alpha = 0.95f)
                            )
                        )
                    )
                    .border(
                        1.dp,
                        Brush.linearGradient(
                            listOf(
                                Color.White.copy(alpha = 0.40f),
                                activeGlowColor.copy(alpha = 0.35f),
                                Color.White.copy(alpha = 0.08f)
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
                        tint = if (isServiceRunning) Glassmorphism.CyberLime else Color(0xFF94A3B8),
                        modifier = Modifier.size(52.dp)
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = if (isServiceRunning) "VÉDETT" else "SZÜNETEL",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Black,
                        letterSpacing = 2.5.sp,
                        color = if (isServiceRunning) Glassmorphism.CyberLime else Color(0xFF94A3B8)
                    )
                }
            }
        }

        // 2. High-End Obsidian Glass Description Card
        GlassCard(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(22.dp)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 22.dp, vertical = 18.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    text = if (isServiceRunning) "A kijelző aktívan védett" else "A védelem kikapcsolva",
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold,
                    color = Color.White,
                    letterSpacing = (-0.5).sp
                )
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = if (isServiceRunning)
                        "Minden vizuális tartalom valós időben, közvetlenül az eszközön kerül ellenőrzésre. Semmilyen képi adat nem hagyja el a telefont."
                    else
                        "A védelem szünetel. A telefon jelenleg nincs védve a veszélyes, felnőtt vagy erőszakos képektől.",
                    fontSize = 13.sp,
                    color = Color(0xFF94A3B8),
                    textAlign = TextAlign.Center,
                    lineHeight = 18.sp
                )
            }
        }

        // 3. Cyber Lime Action Button (Inspired by Hero.tsx "Start Project" Glowing CTA)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp),
            contentAlignment = Alignment.Center
        ) {
            if (!isServiceRunning) {
                // Ambient Glow Halo under the button
                Box(
                    modifier = Modifier
                        .fillMaxWidth(0.96f)
                        .height(56.dp)
                        .clip(RoundedCornerShape(32.dp))
                        .background(Glassmorphism.CyberLime.copy(alpha = 0.35f))
                )
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(60.dp)
                    .clip(RoundedCornerShape(30.dp))
                    .background(
                        if (isServiceRunning)
                            Brush.horizontalGradient(
                                listOf(
                                    Color(0xFF3B0B10).copy(alpha = 0.85f),
                                    Color(0xFF1E0A0D).copy(alpha = 0.95f)
                                )
                            )
                        else
                            Glassmorphism.ProtectionGradient
                    )
                    .border(
                        1.2.dp,
                        if (isServiceRunning) Glassmorphism.GlassBorderDanger else Brush.linearGradient(
                            listOf(Color.White.copy(alpha = 0.6f), Glassmorphism.CyberLime)
                        ),
                        RoundedCornerShape(30.dp)
                    )
                    .clickable { onToggleClick() },
                contentAlignment = Alignment.Center
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center
                ) {
                    Icon(
                        imageVector = if (isServiceRunning) Icons.Default.Lock else Icons.Default.Shield,
                        contentDescription = null,
                        tint = if (isServiceRunning) Glassmorphism.SunsetCoral else Glassmorphism.CyberLimeDark,
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Text(
                        text = if (isServiceRunning) "Védelem leállítása (Szülői PIN)" else "Védelem bekapcsolása",
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Black,
                        letterSpacing = 0.3.sp,
                        color = if (isServiceRunning) Glassmorphism.SunsetCoral else Glassmorphism.CyberLimeDark
                    )
                    if (!isServiceRunning) {
                        Spacer(modifier = Modifier.width(6.dp))
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowForward,
                            contentDescription = null,
                            tint = Glassmorphism.CyberLimeDark,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }
        }
    }
}
