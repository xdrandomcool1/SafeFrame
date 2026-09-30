package com.childsafety.engine.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.childsafety.engine.policy.MaskAction
import com.childsafety.engine.policy.ParentalProfile
import com.childsafety.engine.ui.theme.Glassmorphism

/**
 * Clean category control card showing filtering rules per category.
 */
@Composable
fun CategoryControlCard(
    currentProfile: ParentalProfile,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = Glassmorphism.ObsidianSurface,
        border = androidx.compose.foundation.BorderStroke(1.dp, Color.White.copy(alpha = 0.06f))
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text(
                        text = "Védelmi Kategóriák",
                        fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = Color.White
                    )
                    Text(
                        text = "Automatikus on-device szűrési szabályok",
                        fontSize = 12.sp,
                        color = Color(0xFF94A3B8)
                    )
                }

                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = Glassmorphism.ElectricCyan.copy(alpha = 0.10f)
                ) {
                    Text(
                        text = "${currentProfile.rules.size} aktív",
                        fontSize = 11.sp,
                        color = Glassmorphism.ElectricCyan,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                    )
                }
            }

            HorizontalDivider(color = Color.White.copy(alpha = 0.06f))

            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                currentProfile.rules.forEach { (cat, rule) ->
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = Glassmorphism.ObsidianElevated,
                        border = androidx.compose.foundation.BorderStroke(1.dp, Color.White.copy(alpha = 0.04f))
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 11.dp),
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
}

@Composable
fun ActionBadge(action: MaskAction) {
    val (label, bgColor, textColor) = when (action) {
        MaskAction.MASK_SOLID_SHIELD -> Triple(
            "Tömör Maszk",
            Glassmorphism.CyberLime.copy(alpha = 0.10f),
            Glassmorphism.CyberLime
        )
        MaskAction.MASK_BLUR -> Triple(
            "Homályosítás",
            Glassmorphism.ElectricCyan.copy(alpha = 0.10f),
            Glassmorphism.ElectricCyan
        )
        MaskAction.BLOCK_FULLSCREEN -> Triple(
            "Teljes blokk",
            Glassmorphism.SunsetCoral.copy(alpha = 0.10f),
            Glassmorphism.SunsetCoral
        )
        MaskAction.WARNING_BORDER -> Triple(
            "Figyelmeztetés",
            Glassmorphism.AmberWarning.copy(alpha = 0.10f),
            Glassmorphism.AmberWarning
        )
        MaskAction.ALLOW -> Triple(
            "Engedélyezve",
            Color.White.copy(alpha = 0.04f),
            Color(0xFF94A3B8)
        )
    }

    Surface(
        shape = RoundedCornerShape(6.dp),
        color = bgColor
    ) {
        Text(
            text = label,
            fontSize = 11.sp,
            fontWeight = FontWeight.Medium,
            color = textColor,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
        )
    }
}

data class Quadruple<A, B, C, D>(val first: A, val second: B, val third: C, val fourth: D)
