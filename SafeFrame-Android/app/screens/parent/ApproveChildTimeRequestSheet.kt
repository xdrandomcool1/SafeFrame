package com.childsafety.engine.ui.parent

import com.childsafety.engine.sync.FamilyActions
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.HourglassEmpty
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.childsafety.engine.R
import com.childsafety.engine.family.AnswerNote
import com.childsafety.engine.family.FamilyState
import com.childsafety.engine.family.FamilyStore
import com.childsafety.engine.family.LimitPolicy
import com.childsafety.engine.family.TimeRequest
import com.childsafety.engine.ui.AppActions
import com.childsafety.engine.ui.PinCheck
import com.childsafety.engine.ui.child.GlassSheet
import com.childsafety.engine.ui.child.MinuteChips
import com.childsafety.engine.ui.child.MinuteStepper
import com.childsafety.engine.ui.child.reasonLabel
import com.childsafety.engine.ui.components.Avatar
import com.childsafety.engine.ui.components.CapsuleButton
import com.childsafety.engine.ui.components.GlassChip
import com.childsafety.engine.ui.components.PIN_LENGTH
import com.childsafety.engine.ui.components.PinPad
import com.childsafety.engine.ui.components.PrimaryButton
import kotlinx.coroutines.launch
import com.childsafety.engine.ui.formatClock
import com.childsafety.engine.ui.formatMinutes
import com.childsafety.engine.ui.formatSignalTime
import com.childsafety.engine.ui.minutesPlural
import com.childsafety.engine.ui.theme.Sf
import com.childsafety.engine.ui.theme.SfPalette

/**
 * Parent answers a request (Figma iOS 7:170; Android has no frame yet, so this mirrors it):
 * approve as asked, approve a different amount, or decline.
 */
@Composable
fun ApproveRequestSheet(
    request: TimeRequest,
    childName: String,
    usedMinutes: Int,
    state: FamilyState,
    actions: AppActions,
    onDismiss: () -> Unit
) {
    var granted by rememberSaveable(request.id) { mutableIntStateOf(request.minutes) }
    // 3.7.6: "Most nem" first offers a short note for the child; sending without one is one tap.
    var declining by rememberSaveable(request.id) { androidx.compose.runtime.mutableStateOf(false) }
    // 3.7.11: approving "Leállítás" requires the parent PIN before turning off all protections.
    var confirmingPin by remember(request.id) { androidx.compose.runtime.mutableStateOf(false) }
    var pin by remember(request.id) { androidx.compose.runtime.mutableStateOf("") }
    var pinError by remember(request.id) { androidx.compose.runtime.mutableStateOf<String?>(null) }
    var pinErrors by remember(request.id) { mutableIntStateOf(0) }
    var checkingPin by remember(request.id) { androidx.compose.runtime.mutableStateOf(false) }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val pinWrongText = stringResource(R.string.pin_wrong)
    val pinLockedFormat = stringResource(R.string.pin_locked)
    val haptics = com.childsafety.engine.ui.rememberHaptics()
    // 2.16: after "Mehet" the sheet shows the success moment (ring, check, sand, the minutes) for
    // about a second before it closes. The answer is already sent when it starts.
    var approved by remember { androidx.compose.runtime.mutableStateOf(false) }
    val reduce = com.childsafety.engine.ui.components.rememberReduceMotion()
    androidx.compose.runtime.LaunchedEffect(approved) {
        if (approved) { kotlinx.coroutines.delay(if (reduce) 500L else 1_400L); onDismiss() }
    }

    GlassSheet(onDismiss) {
        if (approved) {
            Column(Modifier.fillMaxWidth().padding(vertical = 12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                com.childsafety.engine.ui.components.SuccessMark(120.dp)
                if (request.isProtectionPause) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        stringResource(R.string.pause_request_approved_mark),
                        style = MaterialTheme.typography.headlineSmall,
                        color = Sf.colors.ink
                    )
                } else {
                    Text("+$granted", style = Sf.numeral.copy(fontSize = 44.sp, lineHeight = 48.sp), color = Sf.colors.ink)
                }
            }
            return@GlassSheet
        }
        if (declining) {
            DeclineWithNote(
                onBack = { declining = false },
                onSend = { note ->
                    FamilyActions.answer(request.id, approve = false, note = note)
                    haptics.reject()
                    onDismiss()
                }
            )
            return@GlassSheet
        }
        if (request.isProtectionPause) {
            if (confirmingPin) {
                PinPad(
                    title = stringResource(R.string.pin_enter),
                    entered = pin,
                    message = pinError,
                    messageIsError = pinError != null,
                    errorCount = pinErrors,
                    enabled = !checkingPin,
                    onChange = { value ->
                        pin = value
                        pinError = null
                        if (value.length == PIN_LENGTH) {
                            checkingPin = true
                            scope.launch {
                                when (val res = actions.checkPin(value)) {
                                    PinCheck.Ok -> {
                                        pin = ""
                                        confirmingPin = false
                                        FamilyActions.answer(request.id, approve = true)
                                        haptics.success()
                                        approved = true
                                    }
                                    PinCheck.Wrong -> {
                                        pin = ""
                                        pinErrors++
                                        pinError = pinWrongText
                                        haptics.reject()
                                    }
                                    is PinCheck.Locked -> {
                                        pin = ""
                                        pinErrors++
                                        pinError = String.format(pinLockedFormat, res.seconds)
                                        haptics.reject()
                                    }
                                }
                                checkingPin = false
                            }
                        }
                    }
                )
                Spacer(Modifier.height(12.dp))
                CapsuleButton(
                    stringResource(R.string.action_cancel),
                    onClick = { confirmingPin = false; pin = ""; pinError = null },
                    modifier = Modifier.fillMaxWidth()
                )
                return@GlassSheet
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Avatar(childName.take(1).uppercase())
                Spacer(Modifier.width(14.dp))
                Column {
                    Text(
                        stringResource(R.string.pause_request_card_title, childName),
                        style = MaterialTheme.typography.headlineSmall.copy(fontSize = 24.sp),
                        color = Sf.colors.ink
                    )
                    Text(
                        formatSignalTime(request.requestedAt),
                        style = MaterialTheme.typography.bodyLarge.copy(fontSize = 16.sp),
                        color = Sf.colors.secondary
                    )
                }
            }
            Spacer(Modifier.height(20.dp))
            Row(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 44.dp)
                    .border(1.dp, Sf.colors.attention.copy(alpha = 0.55f), Sf.buttonShape)
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                verticalAlignment = Alignment.Top
            ) {
                Icon(Icons.Outlined.Shield, contentDescription = null, tint = Sf.colors.attention, modifier = Modifier.size(22.dp))
                Spacer(Modifier.width(12.dp))
                Text(
                    stringResource(R.string.pause_request_sheet_body),
                    style = MaterialTheme.typography.bodyMedium.copy(fontSize = 15.sp),
                    color = Sf.colors.ink
                )
            }
            Spacer(Modifier.height(20.dp))
            PrimaryButton(stringResource(R.string.pause_request_approve_cta), icon = Icons.Outlined.Check, onClick = {
                confirmingPin = true
                pin = ""
                pinError = null
            })
            Spacer(Modifier.height(12.dp))
            CapsuleButton(stringResource(R.string.request_deny), onClick = { declining = true }, modifier = Modifier.fillMaxWidth(), height = 56.dp)
            return@GlassSheet
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Avatar(childName.take(1).uppercase())
            Spacer(Modifier.width(14.dp))
            Column {
                Text(stringResource(R.string.approve_title, childName), style = MaterialTheme.typography.headlineSmall.copy(fontSize = 24.sp), color = Sf.colors.ink)
                Text(
                    listOfNotNull(formatSignalTime(request.requestedAt), request.reason?.let { reasonLabel(it) }).joinToString(" · "),
                    style = MaterialTheme.typography.bodyLarge.copy(fontSize = 16.sp),
                    color = Sf.colors.secondary
                )
            }
        }
        Spacer(Modifier.height(24.dp))
        MinuteStepper(granted, prefix = "+", unit = stringResource(R.string.unit_minutes_today), round = true) { granted = it }
        Spacer(Modifier.height(20.dp))
        // The child's amount plus two neighbours, and a smaller "Csak 10" counter-offer.
        val smaller = (request.minutes / 2 / TimeRequest.STEP_MINUTES * TimeRequest.STEP_MINUTES).coerceAtLeast(TimeRequest.MIN_MINUTES)
        val options = listOf(request.minutes - 10, request.minutes, request.minutes + 5)
            .filter { it in TimeRequest.MIN_MINUTES..TimeRequest.MAX_MINUTES && it != smaller }
        MinuteChips(
            selected = granted,
            options = options + smaller,
            labels = mapOf(smaller to stringResource(R.string.approve_only, smaller))
        ) { granted = it }
        Spacer(Modifier.height(16.dp))

        val now = System.currentTimeMillis()
        val limit = LimitPolicy.limitToday(state, now)
        val limitText = if (state.limits.dailyLimitMinutes == 0) stringResource(R.string.limits_none) else formatMinutes(limit)
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 44.dp)
                .border(1.dp, SfPalette.Ink.copy(alpha = 0.16f), Sf.buttonShape)
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(Icons.Outlined.HourglassEmpty, contentDescription = null, tint = Sf.colors.secondary, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(10.dp))
            Text(
                if (state.limits.downtime.enabled) stringResource(R.string.approve_context, formatMinutes(usedMinutes), limitText, formatClock(state.limits.downtime.startMinute))
                else stringResource(R.string.approve_context_no_downtime, formatMinutes(usedMinutes), limitText),
                style = MaterialTheme.typography.bodyMedium.copy(fontSize = 14.sp),
                color = Sf.colors.secondary
            )
        }
        Spacer(Modifier.height(16.dp))
        PrimaryButton(stringResource(R.string.approve_cta, minutesPlural(granted)), icon = Icons.Outlined.Check, onClick = {
            FamilyActions.answer(request.id, approve = true, granted = granted)
            haptics.success()
            approved = true
        })
        Spacer(Modifier.height(12.dp))
        CapsuleButton(stringResource(R.string.request_deny), onClick = { declining = true }, modifier = Modifier.fillMaxWidth(), height = 56.dp)
    }
}

/** 3.7.6: the optional note with a "no": four quick texts or an own one, at most [AnswerNote.MAX_CHARS]. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DeclineWithNote(onBack: () -> Unit, onSend: (String?) -> Unit) {
    var note by rememberSaveable { androidx.compose.runtime.mutableStateOf("") }
    val quick = stringArrayResource(R.array.answer_note_quick)
    val clean = AnswerNote.clean(note)
    Text(
        stringResource(R.string.answer_note_title),
        style = MaterialTheme.typography.headlineSmall.copy(fontSize = 20.sp),
        color = Sf.colors.ink
    )
    Spacer(Modifier.height(16.dp))
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        quick.forEach { text ->
            GlassChip(text = text, selected = note == text, onClick = { note = if (note == text) "" else text })
        }
    }
    Spacer(Modifier.height(16.dp))
    OutlinedTextField(
        modifier = Modifier.fillMaxWidth(),
        value = note,
        onValueChange = { note = AnswerNote.cut(it.replace('\n', ' '), AnswerNote.MAX_CHARS) },
        placeholder = { Text(stringResource(R.string.answer_note_placeholder), color = Sf.colors.secondary) },
        supportingText = {
            Text(
                stringResource(R.string.answer_note_counter, AnswerNote.length(note), AnswerNote.MAX_CHARS),
                color = Sf.colors.secondary
            )
        },
        singleLine = true,
        textStyle = MaterialTheme.typography.bodyLarge.copy(color = Sf.colors.ink),
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
        shape = Sf.buttonShape,
        colors = OutlinedTextFieldDefaults.colors(
            focusedBorderColor = SfPalette.Primary,
            unfocusedBorderColor = SfPalette.Ink.copy(alpha = 0.16f),
            focusedContainerColor = SfPalette.Raised,
            unfocusedContainerColor = SfPalette.Card,
            cursorColor = SfPalette.Primary
        )
    )
    Spacer(Modifier.height(12.dp))
    PrimaryButton(
        stringResource(if (clean == null) R.string.answer_note_send else R.string.answer_note_send_with),
        onClick = { onSend(clean) }
    )
    Spacer(Modifier.height(12.dp))
    CapsuleButton(stringResource(R.string.answer_note_back), onClick = onBack, modifier = Modifier.fillMaxWidth(), height = 56.dp)
}
