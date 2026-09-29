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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.childsafety.engine.policy.MaskAction
import com.childsafety.engine.policy.ParentalProfile
import com.childsafety.engine.policy.SafetyCategory
import com.childsafety.engine.ui.theme.GlassCard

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

                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(Color.White.copy(alpha = 0.08f))
                        .border(1.dp, Color.White.copy(alpha = 0.12f), RoundedCornerShape(8.dp))
                        .padding(horizontal = 9.dp, vertical = 4.dp)
                ) {
                    Text(
                        text = "${currentProfile.rules.size} aktív",
                        fontSize = 11.sp,
                        color = Color.White,
                        fontWeight = FontWeight.Medium
                    )
                }
            }

            HorizontalDivider(color = Color.White.copy(alpha = 0.08f))

            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                currentProfile.rules.forEach { (cat, rule) ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(Color.White.copy(alpha = 0.03f))
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = cat.displayName,
                            color = Color(0xFFE2E8F0),
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Normal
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
        MaskAction.MASK_SOLID_SHIELD -> Quadruple("Pajzs", Color(0xFF0F261D).copy(alpha = 0.8f), Color(0xFF1B4D3B), Color(0xFF6EE7B7))
        MaskAction.MASK_BLUR -> Quadruple("Homályosítás", Color(0xFF141F30).copy(alpha = 0.8f), Color(0xFF1E3A5F), Color(0xFF93C5FD))
        MaskAction.BLOCK_FULLSCREEN -> Quadruple("Teljes blokk", Color(0xFF2E1214).copy(alpha = 0.8f), Color(0xFF5C1D24), Color(0xFFFCA5A5))
        MaskAction.WARNING_BORDER -> Quadruple("Figyelmeztetés", Color(0xFF2B1D0F).copy(alpha = 0.8f), Color(0xFF523315), Color(0xFFFCD34D))
        MaskAction.ALLOW -> Quadruple("Engedélyezve", Color(0xFF1F242D).copy(alpha = 0.8f), Color(0xFF333B4A), Color(0xFF9CA3AF))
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
            fontWeight = FontWeight.Medium,
            color = textColor
        )
    }
}

data class Quadruple<A, B, C, D>(val first: A, val second: B, val third: C, val fourth: D)
