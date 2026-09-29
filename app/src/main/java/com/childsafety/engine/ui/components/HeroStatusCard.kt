package com.childsafety.engine.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
fun HeroStatusCard(
    isServiceRunning: Boolean,
    onToggleClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Card(
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = Color(0xFF181A20)),
        modifier = modifier
            .fillMaxWidth()
            .border(1.dp, Color(0xFF262933), RoundedCornerShape(20.dp))
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(22.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            // Status Pill Badge (Minimalist & Calm)
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(20.dp))
                    .background(if (isServiceRunning) Color(0xFF0C291E) else Color(0xFF20232B))
                    .border(
                        1.dp,
                        if (isServiceRunning) Color(0xFF16523D) else Color(0xFF2E333F),
                        RoundedCornerShape(20.dp)
                    )
                    .padding(horizontal = 12.dp, vertical = 6.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(7.dp)
                            .clip(CircleShape)
                            .background(if (isServiceRunning) Color(0xFF10B981) else Color(0xFF94A3B8))
                    )
                    Text(
                        text = if (isServiceRunning) "Aktív tartalomvédelem" else "Védelem kikapcsolva",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        color = if (isServiceRunning) Color(0xFF34D399) else Color(0xFF94A3B8)
                    )
                }
            }

            // Central Icon (Calm, Professional)
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = if (isServiceRunning) Color(0xFF14241E) else Color(0xFF20232B),
                border = androidx.compose.foundation.BorderStroke(
                    1.dp,
                    if (isServiceRunning) Color(0xFF1E4636) else Color(0xFF2E333F)
                ),
                modifier = Modifier.size(64.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = if (isServiceRunning) Icons.Default.Shield else Icons.Default.PowerSettingsNew,
                        contentDescription = "Status Icon",
                        tint = if (isServiceRunning) Color(0xFF10B981) else Color(0xFF64748B),
                        modifier = Modifier.size(32.dp)
                    )
                }
            }

            // Description Block
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    text = if (isServiceRunning) "A képernyő védett" else "A védelem szünetel",
                    fontSize = 19.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = Color.White
                )
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = if (isServiceRunning)
                        "A képernyőn megjelenő tartalmak valós időben, közvetlenül az eszközön kerülnek szűrésre. Semmilyen kép nem hagyja el a készüléket."
                    else
                        "A telefon nincs védve a nemkívánatos vizuális tartalmaktól. Érintse meg a gombot az aktiváláshoz.",
                    fontSize = 13.sp,
                    color = Color(0xFF9CA3AF),
                    textAlign = TextAlign.Center,
                    lineHeight = 18.sp
                )
            }

            // Action Button
            if (isServiceRunning) {
                OutlinedButton(
                    onClick = onToggleClick,
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.outlinedButtonColors(
                        contentColor = Color(0xFFF87171)
                    ),
                    border = androidx.compose.foundation.BorderStroke(1.dp, Color(0xFF7F1D1D)),
                    contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Lock,
                            contentDescription = "Lock",
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = "Védelem leállítása (PIN szükséges)",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium
                        )
                    }
                }
            } else {
                Button(
                    onClick = onToggleClick,
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = Color(0xFF4F46E5),
                        contentColor = Color.White
                    ),
                    contentPadding = PaddingValues(horizontal = 24.dp, vertical = 12.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Shield,
                            contentDescription = "Start",
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = "Védelem bekapcsolása",
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }
        }
    }
}
