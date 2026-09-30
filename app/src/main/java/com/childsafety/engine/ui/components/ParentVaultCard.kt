package com.childsafety.engine.ui.components

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.VpnKey
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.childsafety.engine.ui.theme.Glassmorphism

/**
 * Clean Parent Vault Card with PIN management and recovery code display.
 */
@Composable
fun ParentVaultCard(
    isPinConfigured: Boolean,
    lockoutSeconds: Long = 0L,
    recoveryCode: String?,
    onChangePinClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = Glassmorphism.ObsidianSurface,
        border = androidx.compose.foundation.BorderStroke(1.dp, Color.White.copy(alpha = 0.06f))
    ) {
        Column(
            modifier = Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = Glassmorphism.NeonViolet.copy(alpha = 0.12f),
                        modifier = Modifier.size(40.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Default.Lock,
                                contentDescription = null,
                                tint = Glassmorphism.NeonViolet,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }

                    Column {
                        Text(
                            text = "Szülői Biztonsági Tár",
                            fontSize = 16.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = Color.White
                        )
                        Text(
                            text = "Hardveres TEE chip kulcsvédelem",
                            fontSize = 12.sp,
                            color = Color(0xFF94A3B8)
                        )
                    }
                }

                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = Glassmorphism.NeonViolet.copy(alpha = 0.10f)
                ) {
                    Text(
                        text = "TEE aktív",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                        color = Glassmorphism.NeonViolet,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                    )
                }
            }

            HorizontalDivider(color = Color.White.copy(alpha = 0.06f))

            // Lockout warning
            if (lockoutSeconds > 0) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = Glassmorphism.SunsetCoral.copy(alpha = 0.10f),
                    border = androidx.compose.foundation.BorderStroke(1.dp, Glassmorphism.SunsetCoral.copy(alpha = 0.25f))
                ) {
                    Text(
                        text = "Biztonsági zárolás érvényben: feloldás ${lockoutSeconds} mp múlva.",
                        color = Glassmorphism.SunsetCoral,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                    )
                }
            }

            // Change PIN action
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = Glassmorphism.ObsidianElevated,
                border = androidx.compose.foundation.BorderStroke(1.dp, Color.White.copy(alpha = 0.04f)),
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onChangePinClick() }
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = Color.White.copy(alpha = 0.04f),
                            modifier = Modifier.size(34.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = Icons.Default.Key,
                                    contentDescription = null,
                                    tint = Color(0xFFE2E8F0),
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                        }

                        Column {
                            Text(
                                text = "Szülői PIN Kód Beállítása",
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Medium,
                                color = Color.White
                            )
                            Text(
                                text = if (isPinConfigured) "Védve: AES-256 + PBKDF2" else "Nincs beállítva",
                                fontSize = 11.sp,
                                color = Color(0xFF94A3B8)
                            )
                        }
                    }

                    Icon(
                        imageVector = Icons.Default.ChevronRight,
                        contentDescription = null,
                        tint = Color(0xFF64748B),
                        modifier = Modifier.size(18.dp)
                    )
                }
            }

            // Recovery Code Box
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = Glassmorphism.CyberLime.copy(alpha = 0.05f),
                border = androidx.compose.foundation.BorderStroke(1.dp, Glassmorphism.CyberLime.copy(alpha = 0.18f))
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.VpnKey,
                                contentDescription = null,
                                tint = Glassmorphism.CyberLime,
                                modifier = Modifier.size(14.dp)
                            )
                            Text(
                                text = "Vészhelyzeti Helyreállító Kód",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                                color = Glassmorphism.CyberLime
                            )
                        }

                        if (recoveryCode != null) {
                            IconButton(
                                onClick = {
                                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                    val clip = ClipData.newPlainText("Recovery Code", recoveryCode)
                                    cm.setPrimaryClip(clip)
                                    Toast.makeText(context, "Kód kimásolva!", Toast.LENGTH_SHORT).show()
                                },
                                modifier = Modifier.size(28.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.ContentCopy,
                                    contentDescription = "Copy",
                                    tint = Glassmorphism.CyberLime,
                                    modifier = Modifier.size(14.dp)
                                )
                            }
                        }
                    }

                    Text(
                        text = "Ha elfelejti a PIN kódot, ezzel a titkosított mesterkulccsal azonnal feloldhatja a védelmet.",
                        fontSize = 11.sp,
                        color = Color(0xFFCBD5E1),
                        lineHeight = 15.sp
                    )

                    Text(
                        text = recoveryCode ?: "PIN mentése után azonnal generálódik",
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace,
                        color = Color.White,
                        letterSpacing = 2.sp
                    )
                }
            }

            // Security specs
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = "Hardveres Biztonsági Architektúra",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    color = Color(0xFF94A3B8)
                )
                Text(
                    text = "• Hardveres TEE chip kulcstárolás (nem kinyerhető)\n• 100 000 körös PBKDF2 kulcsszármaztatás\n• Időzítés-alapú támadások elleni védelem\n• Fokozatos késleltetésű zárolás (Brute-force védelem)",
                    fontSize = 11.sp,
                    color = Color(0xFF64748B),
                    lineHeight = 16.sp
                )
            }
        }
    }
}
