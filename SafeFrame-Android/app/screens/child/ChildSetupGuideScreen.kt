package com.childsafety.engine.ui.child

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.childsafety.engine.R
import com.childsafety.engine.ui.components.IconTile
import com.childsafety.engine.ui.components.PlateMark
import com.childsafety.engine.ui.components.PrimaryButton
import com.childsafety.engine.ui.components.SecondaryButton
import com.childsafety.engine.ui.theme.Sf
import com.childsafety.engine.ui.theme.SfIcons

/**
 * 2.8.0 (idea 96): the honest step between the child's "Ma" card and Android's own
 * "Start recording or casting?" dialog. Tapping the protection card used to open the system
 * dialog with no explanation at all, which was the biggest place where children refused.
 *
 * The sheet says the three things a child needs before granting screen capture: what the
 * protection looks at (this phone's screen, nothing else), what never leaves the phone (no
 * images, no text) and what the black plate is. Only [onStart] starts the capture; [onDismiss]
 * closes the sheet without asking Android anything. Static, no animation, design-system only.
 */
@Composable
fun InstallGuideSheet(onStart: () -> Unit, onDismiss: () -> Unit) {
    val startA11y = stringResource(R.string.child28_guide_cta_a11y)
    val cancelA11y = stringResource(R.string.child28_guide_cancel_a11y)
    GlassSheet(onDismiss) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
            Text(
                stringResource(R.string.child28_guide_title),
                style = MaterialTheme.typography.headlineSmall.copy(fontSize = 24.sp, lineHeight = 28.sp),
                color = Sf.colors.ink,
                modifier = Modifier.semantics { heading() }
            )
            Spacer(Modifier.height(8.dp))
            Text(
                stringResource(R.string.child28_guide_intro),
                style = MaterialTheme.typography.bodyLarge.copy(fontSize = 15.sp, lineHeight = 21.sp),
                color = Sf.colors.secondary,
                softWrap = true
            )
            Spacer(Modifier.height(18.dp))
            GuidePoint(
                title = stringResource(R.string.child28_guide_sees_title),
                body = stringResource(R.string.child28_guide_sees_body),
                leading = { IconTile(SfIcons.Eye) }
            )
            Spacer(Modifier.height(14.dp))
            GuidePoint(
                title = stringResource(R.string.child28_guide_never_title),
                body = stringResource(R.string.child28_guide_never_body),
                leading = { IconTile(Icons.Outlined.Lock) }
            )
            Spacer(Modifier.height(14.dp))
            GuidePoint(
                title = stringResource(R.string.child28_guide_plate_title),
                body = stringResource(R.string.child28_guide_plate_body),
                leading = { PlateMark() }
            )
            Spacer(Modifier.height(22.dp))
            PrimaryButton(
                text = stringResource(R.string.child28_guide_cta),
                icon = SfIcons.Check,
                onClick = onStart,
                modifier = Modifier.semantics { contentDescription = startA11y }
            )
            Spacer(Modifier.height(6.dp))
            SecondaryButton(
                text = stringResource(R.string.child28_guide_cancel),
                onClick = onDismiss,
                color = Sf.colors.secondary,
                modifier = Modifier.semantics { contentDescription = cancelA11y }
            )
        }
    }
}

/**
 * One fact of the guide: an icon well, a title and a body. The row is one TalkBack stop that
 * reads title and body together, so the point never arrives as two unrelated fragments.
 */
@Composable
private fun GuidePoint(title: String, body: String, leading: @Composable () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) { contentDescription = "$title. $body" },
        verticalAlignment = Alignment.Top
    ) {
        leading()
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(
                title,
                style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
                color = Sf.colors.ink,
                softWrap = true
            )
            Spacer(Modifier.height(2.dp))
            Text(
                body,
                style = MaterialTheme.typography.bodyMedium,
                color = Sf.colors.secondary,
                softWrap = true
            )
        }
    }
}
