package com.childsafety.engine.ui.components

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.VpnKey
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import com.childsafety.engine.ui.theme.GlassPanel
import com.childsafety.engine.ui.theme.LabTag
import com.childsafety.engine.ui.theme.SafeFrameColors
import com.childsafety.engine.ui.theme.SafeFrameFonts
import com.childsafety.engine.ui.theme.SafeFrameTypography
import com.childsafety.engine.ui.theme.SlideButton

/**
 * Parent vault: PIN management, lockout state and the emergency recovery code.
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

    GlassPanel(modifier = modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(
                Modifier
                    .size(44.dp)
                    .clip(CircleShape)
                    .background(SafeFrameColors.Violet.copy(alpha = 0.16f))
                    .border(1.dp, SafeFrameColors.Violet.copy(alpha = 0.4f), CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Icon(Icons.Default.Lock, contentDescription = null, tint = SafeFrameColors.Violet, modifier = Modifier.size(20.dp))
            }
            Column(Modifier.weight(1f)) {
                Text("Szülői Biztonsági Tár", style = SafeFrameTypography.TitleM)
                Text("Hardveres TEE chip kulcsvédelem", style = SafeFrameTypography.Body.copy(fontSize = 12.sp))
            }
            LabTag("TEE aktív", SafeFrameColors.Violet)
        }

        if (lockoutSeconds > 0) {
            Text(
                "Biztonsági zárolás érvényben: feloldás ${lockoutSeconds} mp múlva.",
                style = SafeFrameTypography.BodyStrong.copy(color = SafeFrameColors.Danger, fontSize = 12.sp),
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(SafeFrameColors.Danger.copy(alpha = 0.10f))
                    .border(1.dp, SafeFrameColors.Danger.copy(alpha = 0.35f), RoundedCornerShape(12.dp))
                    .padding(horizontal = 12.dp, vertical = 10.dp)
            )
        }

        // Change PIN row
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(SafeFrameColors.Glass)
                .border(1.dp, SafeFrameColors.Line, RoundedCornerShape(16.dp))
                .clickable(role = Role.Button, onClick = onChangePinClick)
                .padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Icon(Icons.Default.Key, contentDescription = null, tint = SafeFrameColors.White, modifier = Modifier.size(18.dp))
            Column(Modifier.weight(1f)) {
                Text("Szülői PIN Kód Beállítása", style = SafeFrameTypography.BodyStrong.copy(fontSize = 13.sp))
                Text(
                    if (isPinConfigured) "Védve: AES-256 + PBKDF2" else "Nincs beállítva",
                    style = SafeFrameTypography.Body.copy(fontSize = 11.sp)
                )
            }
            Text("→", style = SafeFrameTypography.Label.copy(color = SafeFrameColors.Violet, fontSize = 16.sp))
        }

        // Recovery code
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(16.dp))
                .background(SafeFrameColors.Cyan.copy(alpha = 0.05f))
                .border(1.dp, SafeFrameColors.Cyan.copy(alpha = 0.25f), RoundedCornerShape(16.dp))
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.VpnKey, contentDescription = null, tint = SafeFrameColors.Cyan, modifier = Modifier.size(14.dp))
                Text(
                    "Vészhelyzeti Helyreállító Kód".uppercase(),
                    style = SafeFrameTypography.Micro.copy(color = SafeFrameColors.Cyan),
                    modifier = Modifier.padding(start = 8.dp).weight(1f)
                )
                if (recoveryCode != null) {
                    IconButton(onClick = {
                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        cm.setPrimaryClip(ClipData.newPlainText("Recovery Code", recoveryCode))
                        Toast.makeText(context, "Kód kimásolva!", Toast.LENGTH_SHORT).show()
                    }) {
                        Icon(Icons.Default.ContentCopy, contentDescription = "Copy", tint = SafeFrameColors.Cyan, modifier = Modifier.size(16.dp))
                    }
                }
            }
            Text(
                "Ha elfelejti a PIN kódot, ezzel a titkosított mesterkulccsal azonnal feloldhatja a védelmet.",
                style = SafeFrameTypography.Body.copy(fontSize = 11.sp, lineHeight = 17.sp)
            )
            Text(
                recoveryCode ?: "PIN mentése után azonnal generálódik",
                style = if (recoveryCode != null)
                    SafeFrameTypography.Value.copy(fontSize = 20.sp, fontFamily = SafeFrameFonts.SpaceMono, letterSpacing = 0.12.em)
                else SafeFrameTypography.Body.copy(color = SafeFrameColors.White)
            )
        }

        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Hardveres Biztonsági Architektúra".uppercase(), style = SafeFrameTypography.Micro)
            Text(
                "• Hardveres TEE chip kulcstárolás (nem kinyerhető)\n• 100 000 körös PBKDF2 kulcsszármaztatás\n• Időzítés-alapú támadások elleni védelem\n• Fokozatos késleltetésű zárolás (Brute-force védelem)",
                style = SafeFrameTypography.Body.copy(fontSize = 11.sp, lineHeight = 18.sp)
            )
        }

        SlideButton(text = "Szülői PIN Kód Beállítása", onClick = onChangePinClick, modifier = Modifier.fillMaxWidth())
    }
}
