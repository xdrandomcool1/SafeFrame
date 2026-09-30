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
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.childsafety.engine.ui.theme.Glassmorphism

/**
 * Clean, minimal Hero Status Card.
 * No radar pulses, no neon rings. Just a calm status indicator.
 */
@Composable
fun GlassStatusHero(
    isServiceRunning: Boolean,
    onToggleClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val statusColor by animateColorAsState(
        targetValue = if (isServiceRunning) Glassmorphism.CyberLime else Color(0xFF64748B),
        animationSpec = tween(400),
        label = "statusColor"
    )

    Column(
        modifier = modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(20.dp)
    ) {
        // Status pill tag
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = if (isServiceRunning) Glassmorphism.CyberLime.copy(alpha = 0.08f)
                    else Glassmorphism.ObsidianMuted,
            border = androidx.compose.foundation.BorderStroke(
                1.dp,
                if (isServiceRunning) Glassmorphism.CyberLime.copy(alpha = 0.25f)
                else Color.White.copy(alpha = 0.08f)
            )
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(6.dp)
                        .clip(CircleShape)
                        .background(statusColor)
                )
                Text(
                    text = if (isServiceRunning) "On-device AI aktív" else "Védelem készenlétben",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    color = if (isServiceRunning) Glassmorphism.CyberLime else Color(0xFF94A3B8)
                )
            }
        }

        // Central status icon
        Surface(
            shape = CircleShape,
            color = if (isServiceRunning) Color(0xFF0D251C) else Glassmorphism.ObsidianElevated,
            border = androidx.compose.foundation.BorderStroke(
                1.5.dp,
                if (isServiceRunning) Glassmorphism.CyberLime.copy(alpha = 0.30f)
                else Color.White.copy(alpha = 0.08f)
            ),
            modifier = Modifier
                .size(140.dp)
                .clickable { onToggleClick() }
        ) {
            Column(
                modifier = Modifier.fillMaxSize(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                Icon(
                    imageVector = if (isServiceRunning) Icons.Default.Shield else Icons.Default.PowerSettingsNew,
                    contentDescription = "Status",
                    tint = statusColor,
                    modifier = Modifier.size(48.dp)
                )
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = if (isServiceRunning) "VÉDETT" else "SZÜNETEL",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.5.sp,
                    color = statusColor
                )
            }
        }

        // Description card
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = Glassmorphism.ObsidianSurface,
            border = androidx.compose.foundation.BorderStroke(1.dp, Color.White.copy(alpha = 0.06f)),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 16.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    text = if (isServiceRunning) "A kijelző aktívan védett" else "A védelem kikapcsolva",
                    fontSize = 18.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = Color.White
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

        // Action button
        Button(
            onClick = onToggleClick,
            modifier = Modifier
                .fillMaxWidth()
                .height(52.dp),
            shape = RoundedCornerShape(14.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = if (isServiceRunning) Glassmorphism.ObsidianElevated
                                 else Glassmorphism.CyberLime
            ),
            border = if (isServiceRunning) androidx.compose.foundation.BorderStroke(
                1.dp, Glassmorphism.SunsetCoral.copy(alpha = 0.35f)
            ) else null
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center
            ) {
                Icon(
                    imageVector = if (isServiceRunning) Icons.Default.Lock else Icons.Default.Shield,
                    contentDescription = null,
                    tint = if (isServiceRunning) Glassmorphism.SunsetCoral else Color.White,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(10.dp))
                Text(
                    text = if (isServiceRunning) "Védelem leállítása (Szülői PIN)" else "Védelem bekapcsolása",
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = if (isServiceRunning) Glassmorphism.SunsetCoral else Color.White
                )
                if (!isServiceRunning) {
                    Spacer(modifier = Modifier.width(6.dp))
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowForward,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(16.dp)
                    )
                }
            }
        }
    }
}
