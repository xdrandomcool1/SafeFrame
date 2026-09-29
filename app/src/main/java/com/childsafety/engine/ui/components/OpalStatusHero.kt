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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Opal / Apple Screen Time Inspired Hero Centerpiece.
 * Organic mineral aesthetics, calm peace-of-mind messaging, and an oversized tactile switch.
 */
@Composable
fun OpalStatusHero(
    isServiceRunning: Boolean,
    onToggleClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val ringBgColor by animateColorAsState(
        targetValue = if (isServiceRunning) Color(0xFF0D251C) else Color(0xFF161922),
        animationSpec = tween(500),
        label = "ringBg"
    )

    val ringBorderColor by animateColorAsState(
        targetValue = if (isServiceRunning) Color(0xFF1E523E) else Color(0xFF242938),
        animationSpec = tween(500),
        label = "ringBorder"
    )

    val iconTint by animateColorAsState(
        targetValue = if (isServiceRunning) Color(0xFF34D399) else Color(0xFF64748B),
        animationSpec = tween(500),
        label = "iconTint"
    )

    Column(
        modifier = modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(22.dp)
    ) {
        // 1. Organic Circular Status Dial
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.size(170.dp)
        ) {
            // Outer concentric subtle aura
            Box(
                modifier = Modifier
                    .size(170.dp)
                    .clip(CircleShape)
                    .border(1.dp, ringBorderColor.copy(alpha = 0.5f), CircleShape)
            )

            // Inner solid tactile disc
            Surface(
                shape = CircleShape,
                color = ringBgColor,
                border = androidx.compose.foundation.BorderStroke(1.5.dp, ringBorderColor),
                modifier = Modifier.size(136.dp)
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    Icon(
                        imageVector = if (isServiceRunning) Icons.Default.Shield else Icons.Default.PowerSettingsNew,
                        contentDescription = "Status",
                        tint = iconTint,
                        modifier = Modifier.size(42.dp)
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = if (isServiceRunning) "VÉDETT" else "SZÜNETEL",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 1.5.sp,
                        color = iconTint
                    )
                }
            }
        }

        // 2. Peace of Mind Headline & Subtext
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.padding(horizontal = 16.dp)
        ) {
            Text(
                text = if (isServiceRunning) "Képernyő biztonságban" else "A védelem ki van kapcsolva",
                fontSize = 22.sp,
                fontWeight = FontWeight.Bold,
                color = Color.White
            )
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = if (isServiceRunning)
                    "A telefon képernyőjét közvetlenül a készüléken szűri a rendszer. Nulla képi adat hagyja el a telefont."
                else
                    "A telefon védtelen a nemkívánatos felnőtt és erőszakos tartalmakkal szemben.",
                fontSize = 13.sp,
                color = Color(0xFF94A3B8),
                textAlign = TextAlign.Center,
                lineHeight = 18.sp
            )
        }

        // 3. Tactile Master Capsule Toggle (Oversized, Delightful Touch Target)
        Surface(
            shape = RoundedCornerShape(32.dp),
            color = if (isServiceRunning) Color(0xFF1A1D24) else Color(0xFF4F46E5),
            border = androidx.compose.foundation.BorderStroke(
                1.dp,
                if (isServiceRunning) Color(0xFF7F1D1D) else Color(0xFF6366F1)
            ),
            modifier = Modifier
                .fillMaxWidth(0.92f)
                .height(60.dp)
                .clip(RoundedCornerShape(32.dp))
                .clickable { onToggleClick() }
        ) {
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 20.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center
            ) {
                Icon(
                    imageVector = if (isServiceRunning) Icons.Default.Lock else Icons.Default.Check,
                    contentDescription = null,
                    tint = if (isServiceRunning) Color(0xFFF87171) else Color.White,
                    modifier = Modifier.size(20.dp)
                )
                Spacer(modifier = Modifier.width(10.dp))
                Text(
                    text = if (isServiceRunning) "Védelem leállítása (Szülői PIN)" else "Védelem bekapcsolása",
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = if (isServiceRunning) Color(0xFFF87171) else Color.White
                )
            }
        }
    }
}
