package com.childsafety.engine.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.childsafety.engine.policy.ParentalProfile
import com.childsafety.engine.ui.theme.GlassPanel
import com.childsafety.engine.ui.theme.LabTag
import com.childsafety.engine.ui.theme.SafeFrameColors
import com.childsafety.engine.ui.theme.SafeFrameTypography

/**
 * Active protection profile. There is a single uncompromising profile today, so this is a
 * status card; [onProfileSelected] stays for when more profiles exist.
 */
@Composable
fun ProfileSelector(
    selectedProfile: ParentalProfile = ParentalProfile.STRICT,
    onProfileSelected: (ParentalProfile) -> Unit = {},
    modifier: Modifier = Modifier
) {
    GlassPanel(modifier = modifier.fillMaxWidth(), strong = true) {
        Text("VÉDELMI SZINT & SZABÁLYRENDSZER", style = SafeFrameTypography.Micro)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .clip(CircleShape)
                    .background(Brush.radialGradient(listOf(SafeFrameColors.Violet.copy(alpha = 0.45f), SafeFrameColors.VioletDeep.copy(alpha = 0.1f))))
                    .border(1.dp, SafeFrameColors.Line, CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Icon(Icons.Default.Shield, contentDescription = "Szigorú védelem", tint = SafeFrameColors.White, modifier = Modifier.size(22.dp))
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(selectedProfile.name, style = SafeFrameTypography.TitleM.copy(fontSize = 15.sp), modifier = Modifier.weight(1f, fill = false))
                    LabTag("● Aktív")
                }
                Text(selectedProfile.description, style = SafeFrameTypography.Body.copy(fontSize = 12.sp, lineHeight = 18.sp))
            }
        }
        Text("Egységes, kompromisszummentes hardveres védelem", style = SafeFrameTypography.Micro.copy(color = SafeFrameColors.Faint))
    }
}
