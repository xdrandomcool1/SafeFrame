package com.childsafety.engine.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.childsafety.engine.policy.MaskAction
import com.childsafety.engine.policy.ParentalProfile
import com.childsafety.engine.ui.theme.GlassCard
import com.childsafety.engine.ui.theme.Glassmorphism

/**
 * Gorgeous Obsidian Category Control Card.
 * Displays categorized on-device filtering rules with luminous pill badges.
 */
@Composable
fun CategoryControlCard(
    currentProfile: ParentalProfile,
    modifier: Modifier = Modifier
) {
    GlassCard(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(26.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text(
                        text = "Védelmi Kategóriák",
                        fontSize = 17.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color.White,
                        letterSpacing = (-0.3).sp
                    )
                    Text(
                        text = "Automatikus on-device szűrési szabályok",
                        fontSize = 12.sp,
                        color = Color(0xFF94A3B8)
                    )
                }

                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(Glassmorphism.ElectricCyan.copy(alpha = 0.12f))
                        .border(1.dp, Glassmorphism.ElectricCyan.copy(alpha = 0.35f), RoundedCornerShape(8.dp))
                        .padding(horizontal = 9.dp, vertical = 4.dp)
                ) {
                    Text(
                        text = "${currentProfile.rules.size} aktív",
                        fontSize = 11.sp,
                        color = Glassmorphism.ElectricCyan,
                        fontWeight = FontWeight.Bold
                    )
                }
            }

            HorizontalDivider(color = Color.White.copy(alpha = 0.08f))

            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                currentProfile.rules.forEach { (cat, rule) ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(Color.White.copy(alpha = 0.03f))
                            .border(
                                1.dp,
                                Brush.linearGradient(
                                    listOf(Color.White.copy(alpha = 0.08f), Color.Transparent)
                                ),
                                RoundedCornerShape(14.dp)
                            )
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = cat.displayName,
                            color = Color(0xFFE2E8F0),
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium
                        )

                        ActionBadge(action = rule.action)
                    }
                }
            }
        }
    }
}

@Composable
fun ActionBadge(action: MaskAction) {
    val (label, bgColor, borderColor, textColor) = when (action) {
        MaskAction.MASK_SOLID_SHIELD -> Quadruple(
            "Tömör Maszk",
            Glassmorphism.CyberLime.copy(alpha = 0.12f),
            Glassmorphism.CyberLime.copy(alpha = 0.40f),
            Glassmorphism.CyberLime
        )
        MaskAction.MASK_BLUR -> Quadruple(
            "Homályosítás",
            Glassmorphism.ElectricCyan.copy(alpha = 0.12f),
            Glassmorphism.ElectricCyan.copy(alpha = 0.40f),
            Glassmorphism.ElectricCyan
        )
        MaskAction.BLOCK_FULLSCREEN -> Quadruple(
            "Teljes blokk",
            Glassmorphism.SunsetCoral.copy(alpha = 0.15f),
            Glassmorphism.SunsetCoral.copy(alpha = 0.45f),
            Glassmorphism.SunsetCoral
        )
        MaskAction.WARNING_BORDER -> Quadruple(
            "Figyelmeztetés",
            Glassmorphism.AmberWarning.copy(alpha = 0.12f),
            Glassmorphism.AmberWarning.copy(alpha = 0.40f),
            Glassmorphism.AmberWarning
        )
        MaskAction.ALLOW -> Quadruple(
            "Engedélyezve",
            Color.White.copy(alpha = 0.05f),
            Color.White.copy(alpha = 0.15f),
            Color(0xFF94A3B8)
        )
    }

    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(bgColor)
            .border(1.dp, borderColor, RoundedCornerShape(8.dp))
            .padding(horizontal = 10.dp, vertical = 4.dp)
    ) {
        Text(
            text = label,
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
            color = textColor
        )
    }
}

data class Quadruple<A, B, C, D>(val first: A, val second: B, val third: C, val fourth: D)
