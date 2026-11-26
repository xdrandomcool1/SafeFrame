package com.childsafety.engine.ui.child

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.childsafety.engine.R
import com.childsafety.engine.family.RequestReason
import com.childsafety.engine.family.TimeRequest
import com.childsafety.engine.sync.FamilyActions
import com.childsafety.engine.ui.components.GlassChip
import com.childsafety.engine.ui.components.PrimaryButton
import com.childsafety.engine.ui.components.SecondaryButton
import com.childsafety.engine.ui.minutesPlural
import com.childsafety.engine.ui.theme.Sf
import com.childsafety.engine.ui.theme.SfIcons

/** 2.10.0: the amounts offered one tap away on the pass sheet, 5-minute steps like the slider. */
private val PASS_MINUTES: List<Int> = listOf(5, 10, 15, 20, 25, 30)

/** Where the sheet opens: the same 15 minutes [RequestTimeSheet]'s one-tap row sends. */
private const val DEFAULT_PASS_MINUTES = 15

/** Space between the sheet's blocks (the request sheet's own gap is private to its file). */
private val PassGap = 18.dp

/**
 * 2.10.0: "Kérj egy kis időt" — the child's next step after something was covered.
 *
 * This is a thin, differently framed entry point to the **existing** time-request flow, not a
 * new one. It sends exactly what [RequestTimeSheet] sends: [FamilyActions.requestMoreTime] with
 * a number of minutes and an optional [RequestReason] from the existing fixed list, which goes
 * out as the existing `TIME_REQUEST` wire message. No new reason, no new message type, no new
 * field: an older app and the relay keep understanding it. The only thing that is different is
 * the framing — the copy starts from a mask ("you do not have to explain why") instead of from
 * the day's limit, and it is one screen: chips, a stepper and the reason chips, no wizard.
 *
 * [onRequest] is called **after** the request has already been sent, so a host can close itself
 * or show a confirmation. It must not send the request again.
 *
 * [maxMinutes] caps what can be asked for (clamped to the wire's own 5–120 range); the parent's
 * answer, granting or refusing, is unchanged.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AskForPassSheet(
    onDismiss: () -> Unit,
    onRequest: (minutes: Int) -> Unit,
    maxMinutes: Int = 120
) {
    val cap = maxMinutes.coerceIn(TimeRequest.MIN_MINUTES, TimeRequest.MAX_MINUTES)
    var minutes by rememberSaveable { mutableIntStateOf(DEFAULT_PASS_MINUTES.coerceAtMost(cap)) }
    var reason by rememberSaveable { mutableStateOf<RequestReason?>(null) }
    val sendLabel = stringResource(R.string.child10_pass_send, minutesPlural(minutes))
    val sendA11y = stringResource(R.string.child10_pass_send_a11y, minutesPlural(minutes))
    val closeA11y = stringResource(R.string.child10_pass_close_a11y)

    GlassSheet(onDismiss) {
        // One screen, but it scrolls: at 1.3x font scale the reasons and the send button would
        // otherwise run past the bottom of a short phone.
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
            Text(
                stringResource(R.string.child10_pass_title),
                style = MaterialTheme.typography.headlineSmall.copy(fontSize = 24.sp, lineHeight = 28.sp),
                color = Sf.colors.ink,
                modifier = Modifier.semantics { heading() }
            )
            Spacer(Modifier.height(8.dp))
            Text(
                stringResource(R.string.child10_pass_intro),
                style = MaterialTheme.typography.bodyLarge.copy(fontSize = 15.sp, lineHeight = 21.sp),
                color = Sf.colors.secondary,
                softWrap = true
            )
            Spacer(Modifier.height(PassGap))

            Text(
                stringResource(R.string.child10_pass_minutes),
                style = MaterialTheme.typography.bodyLarge.copy(fontSize = 15.sp, lineHeight = 20.sp, fontWeight = FontWeight.Medium),
                color = Sf.text70,
                modifier = Modifier.semantics { heading() }
            )
            Spacer(Modifier.height(10.dp))
            // The amounts, then the stepper for anything between them. Both are the shared
            // controls of the request sheet, so the two entry points cannot drift apart.
            MinuteChips(
                selected = minutes,
                options = PASS_MINUTES.filter { it <= cap },
                onSelect = { minutes = it.coerceAtMost(cap) }
            )
            Spacer(Modifier.height(PassGap))
            MinuteStepper(minutes) { minutes = it.coerceIn(TimeRequest.MIN_MINUTES, cap) }
            Spacer(Modifier.height(PassGap))

            Text(
                stringResource(R.string.child10_pass_reason),
                style = MaterialTheme.typography.bodyLarge.copy(fontSize = 15.sp, lineHeight = 20.sp, fontWeight = FontWeight.Medium),
                color = Sf.text70
            )
            Spacer(Modifier.height(10.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                RequestReason.entries.forEach { r ->
                    GlassChip(
                        text = reasonLabel(r),
                        selected = reason == r,
                        onClick = { reason = if (reason == r) null else r }
                    )
                }
            }
            Spacer(Modifier.height(PassGap))

            PrimaryButton(
                text = sendLabel,
                icon = SfIcons.Send,
                onClick = {
                    // The existing flow, unchanged: the same store call and the same wire message.
                    FamilyActions.requestMoreTime(minutes, reason)
                    onRequest(minutes)
                    onDismiss()
                },
                modifier = Modifier.semantics(mergeDescendants = true) { contentDescription = sendA11y }
            )
            Spacer(Modifier.height(4.dp))
            SecondaryButton(
                text = stringResource(R.string.child10_pass_close),
                onClick = onDismiss,
                color = Sf.colors.secondary,
                modifier = Modifier.semantics { contentDescription = closeA11y }
            )
            Spacer(Modifier.height(6.dp))
            Text(
                stringResource(R.string.child10_pass_note),
                style = MaterialTheme.typography.bodyMedium.copy(fontSize = 13.sp, lineHeight = 19.sp),
                color = Sf.colors.muted,
                softWrap = true
            )
        }
    }
}
