package com.childsafety.engine.ui.pairing

import android.app.Activity
import android.app.TimePickerDialog
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Bedtime
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.School
import androidx.compose.material.icons.outlined.Timer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.credentials.exceptions.GetCredentialException
import androidx.credentials.exceptions.NoCredentialException
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.childsafety.engine.R
import com.childsafety.engine.core.sync.RelayException
import com.childsafety.engine.family.FamilyStore
import com.childsafety.engine.family.Limits
import com.childsafety.engine.sync.FamilyActions
import com.childsafety.engine.sync.GoogleSignInErrors
import com.childsafety.engine.sync.ParentAccount
import com.childsafety.engine.sync.ParentProfile
import com.childsafety.engine.ui.AppActions
import com.childsafety.engine.ui.components.ArchStage
import com.childsafety.engine.ui.components.CapsuleButton
import com.childsafety.engine.ui.components.DustMode
import com.childsafety.engine.ui.components.GroupRow
import com.childsafety.engine.ui.components.InsetGroup
import com.childsafety.engine.ui.components.PrimaryButton
import com.childsafety.engine.ui.components.RevealHeadline
import com.childsafety.engine.ui.components.RowDivider
import com.childsafety.engine.ui.components.SandDust
import com.childsafety.engine.ui.components.SettlingDots
import com.childsafety.engine.ui.components.ShieldMark
import com.childsafety.engine.ui.components.ToggleRow
import com.childsafety.engine.ui.formatClock
import com.childsafety.engine.ui.formatMinutes
import com.childsafety.engine.ui.theme.ScreenBackground
import com.childsafety.engine.ui.theme.Sf
import com.childsafety.engine.ui.theme.SfPalette
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

private fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

/**
 * Mandatory parent Google sign-in. This deliberately does not call enableBackup: before pairing
 * there is no family to seal, and backup/restore remains a separate parent choice in Settings.
 */
@Composable
fun ParentGoogleSignInCard(
    onSignedIn: () -> Unit = {},
    existingUser: Boolean = false,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val status by ParentAccount.status.collectAsStateWithLifecycle()
    // Not saved: the running sign-in does not survive a recreated activity, so a saved `true` would
    // leave the button disabled for good.
    var busy by remember { mutableStateOf(false) }
    var errorRes by rememberSaveable { mutableStateOf<Int?>(null) }
    var errorDetail by rememberSaveable { mutableStateOf<String?>(null) }

    Column(
        modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Text(
            stringResource(R.string.parent_google_title),
            style = MaterialTheme.typography.headlineSmall,
            color = Sf.colors.ink,
            textAlign = TextAlign.Center
        )
        Text(
            stringResource(if (existingUser) R.string.parent_google_existing_body else R.string.parent_google_body),
            style = MaterialTheme.typography.bodyLarge,
            color = Sf.colors.secondary,
            textAlign = TextAlign.Center
        )
        if (!ParentAccount.isConfigured && !status.signedIn) {
            Text(
                stringResource(R.string.parent_google_config_error),
                style = MaterialTheme.typography.bodyMedium,
                color = Sf.colors.attention,
                textAlign = TextAlign.Center
            )
        }
        PrimaryButton(
            stringResource(if (status.signedIn) R.string.action_continue else R.string.parent_google_action),
            enabled = status.signedIn || (!busy && ParentAccount.isConfigured),
            onClick = {
                // Restored sign-in never auto-advances: Back remains usable, and Continue is an
                // explicit choice. A new sign-in advances only after the relay accepted it.
                if (status.signedIn) {
                    onSignedIn()
                } else {
                    val activity = context.findActivity()
                    if (activity == null) {
                        errorRes = R.string.parent_google_error
                    } else {
                        busy = true
                        errorRes = null
                        errorDetail = null
                        scope.launch {
                            try {
                                val token = ParentAccount.googleIdToken(activity)
                                ParentAccount.signIn(context, token)
                                onSignedIn()
                            } catch (e: Throwable) {
                                val closed = GoogleSignInErrors.closedByUser(e)
                                errorDetail = if (closed) null else GoogleSignInErrors.detail(e)
                                errorRes = when {
                                    closed -> null
                                    e is NoCredentialException -> R.string.google_err_no_account
                                    e is GetCredentialException -> R.string.google_err_failed
                                    e is RelayException -> when (e.code) {
                                        "accounts_disabled" -> R.string.google_err_disabled
                                        "bad_id_token" -> R.string.google_err_failed
                                        "rate_limited" -> R.string.pairing_err_rate
                                        else -> R.string.parent_google_error
                                    }
                                    else -> R.string.parent_google_error
                                }
                            }
                            busy = false
                        }
                    }
                }
            }
        )
        if (busy) SettlingDots(Modifier.align(Alignment.CenterHorizontally))
        if (status.signedIn) {
            Text(
                stringResource(R.string.parent_google_success),
                style = MaterialTheme.typography.bodyMedium,
                color = Sf.colors.ok,
                textAlign = TextAlign.Center
            )
        }
        errorRes?.let {
            Text(
                stringResource(it),
                style = MaterialTheme.typography.bodyMedium,
                color = Sf.colors.attention,
                textAlign = TextAlign.Center
            )
            errorDetail?.let { detail ->
                Text(
                    stringResource(R.string.google_err_detail, detail),
                    style = MaterialTheme.typography.bodySmall,
                    color = Sf.colors.muted,
                    textAlign = TextAlign.Center
                )
            }
        }
    }
}

private enum class ProfileStep { NAME, WELCOME, PERSONALIZE }

/** Name -> personalized welcome -> existing Limits personalization -> completed profile. */
@Composable
fun ParentProfileOnboarding(
    onComplete: () -> Unit = {},
    onWipe: (() -> Unit)? = null
) {
    val context = LocalContext.current
    remember { ParentProfile.load(context) }
    val profile by ParentProfile.state.collectAsStateWithLifecycle()
    val family by FamilyStore.state.collectAsStateWithLifecycle()
    var step by rememberSaveable { mutableStateOf(ProfileStep.NAME) }
    var name by rememberSaveable { mutableStateOf(profile.name) }
    var limits by remember { mutableStateOf(family.limits) }

    fun saveName() {
        val clean = ParentProfile.saveName(context, name)
        if (clean.isNotBlank()) {
            name = clean
            step = ProfileStep.WELCOME
        }
    }

    fun complete(saveLimits: Boolean) {
        if (saveLimits) FamilyActions.updateLimits(limits)
        ParentProfile.markCompleted(context)
        onComplete()
    }

    ScreenBackground {
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 24.dp)
                .widthIn(max = 640.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(18.dp)
        ) {
            AnimatedContent(
                targetState = step,
                transitionSpec = { fadeIn() togetherWith fadeOut() },
                label = "parent-profile-onboarding"
            ) { current ->
                Column(
                    Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(18.dp)
                ) {
                    when (current) {
                        ProfileStep.NAME -> {
                            Text(
                                stringResource(R.string.parent_name_title),
                                style = MaterialTheme.typography.headlineSmall,
                                color = Sf.colors.ink,
                                textAlign = TextAlign.Center
                            )
                            Text(
                                stringResource(R.string.parent_name_body),
                                style = MaterialTheme.typography.bodyLarge,
                                color = Sf.colors.secondary,
                                textAlign = TextAlign.Center
                            )
                            OutlinedTextField(
                                value = name,
                                onValueChange = { name = it.take(30) },
                                modifier = Modifier.fillMaxWidth(),
                                singleLine = true,
                                placeholder = { Text(stringResource(R.string.parent_name_hint)) },
                                keyboardOptions = KeyboardOptions(
                                    capitalization = KeyboardCapitalization.Words,
                                    imeAction = ImeAction.Done
                                ),
                                keyboardActions = KeyboardActions(onDone = { if (name.isNotBlank()) saveName() })
                            )
                            PrimaryButton(
                                stringResource(R.string.action_continue),
                                enabled = name.isNotBlank(),
                                onClick = ::saveName
                            )
                        }

                        ProfileStep.WELCOME -> {
                            Box(Modifier.fillMaxWidth().height(300.dp), contentAlignment = Alignment.Center) {
                                SandDust(
                                    Modifier.fillMaxSize(),
                                    mode = DustMode.BEAM,
                                    count = 38,
                                    durationMs = 4_200L
                                )
                                ArchStage(width = 190.dp, warm = true) {
                                    ShieldMark(Modifier.size(92.dp), color = SfPalette.Ink)
                                }
                            }
                            RevealHeadline(
                                stringResource(R.string.parent_welcome_title, profile.name),
                                style = MaterialTheme.typography.headlineMedium,
                                color = Sf.colors.ink,
                                textAlign = TextAlign.Center
                            )
                            Text(
                                stringResource(R.string.parent_welcome_body),
                                style = MaterialTheme.typography.bodyLarge,
                                color = Sf.colors.secondary,
                                textAlign = TextAlign.Center
                            )
                            PrimaryButton(
                                stringResource(R.string.parent_welcome_cta),
                                onClick = { step = ProfileStep.PERSONALIZE }
                            )
                        }

                        ProfileStep.PERSONALIZE -> {
                            Text(
                                stringResource(R.string.parent_personalize_title),
                                style = MaterialTheme.typography.headlineSmall,
                                color = Sf.colors.ink,
                                textAlign = TextAlign.Center
                            )
                            Text(
                                stringResource(R.string.parent_personalize_body),
                                style = MaterialTheme.typography.bodyLarge,
                                color = Sf.colors.secondary,
                                textAlign = TextAlign.Center
                            )
                            InsetGroup(header = stringResource(R.string.parent_personalize_daily)) {
                                Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                                    Text(
                                        if (limits.dailyLimitMinutes == 0) stringResource(R.string.limits_none)
                                        else formatMinutes(limits.dailyLimitMinutes),
                                        style = MaterialTheme.typography.titleLarge,
                                        color = Sf.colors.ink
                                    )
                                    Slider(
                                        value = limits.dailyLimitMinutes.toFloat(),
                                        onValueChange = { value ->
                                            val minutes = (value.roundToInt() / 15 * 15)
                                                .coerceIn(0, Limits.MAX_LIMIT_MINUTES)
                                            limits = limits.copy(dailyLimitMinutes = minutes)
                                        },
                                        valueRange = 0f..Limits.MAX_LIMIT_MINUTES.toFloat(),
                                        steps = Limits.MAX_LIMIT_MINUTES / 15 - 1
                                    )
                                }
                            }
                            InsetGroup(header = stringResource(R.string.parent_personalize_downtime)) {
                                ToggleRow(
                                    title = stringResource(R.string.limits_downtime_title),
                                    icon = Icons.Outlined.Bedtime,
                                    checked = limits.downtime.enabled,
                                    onCheckedChange = { enabled ->
                                        limits = limits.copy(downtime = limits.downtime.copy(enabled = enabled))
                                    }
                                )
                                if (limits.downtime.enabled) {
                                    RowDivider()
                                    OnboardingTimeRow(
                                        title = stringResource(R.string.limits_downtime_from),
                                        minute = limits.downtime.startMinute,
                                        icon = Icons.Outlined.Schedule
                                    ) { minute ->
                                        limits = limits.copy(downtime = limits.downtime.copy(startMinute = minute))
                                    }
                                    RowDivider()
                                    OnboardingTimeRow(
                                        title = stringResource(R.string.limits_downtime_to),
                                        minute = limits.downtime.endMinute,
                                        icon = Icons.Outlined.Schedule
                                    ) { minute ->
                                        limits = limits.copy(downtime = limits.downtime.copy(endMinute = minute))
                                    }
                                }
                            }
                            InsetGroup(header = stringResource(R.string.parent_personalize_school)) {
                                ToggleRow(
                                    title = stringResource(R.string.school101_toggle),
                                    icon = Icons.Outlined.School,
                                    checked = limits.school.enabled,
                                    onCheckedChange = { enabled ->
                                        limits = limits.copy(school = limits.school.copy(enabled = enabled))
                                    }
                                )
                                if (limits.school.enabled) {
                                    RowDivider()
                                    OnboardingTimeRow(
                                        title = stringResource(R.string.limits_downtime_from),
                                        minute = limits.school.startMinute,
                                        icon = Icons.Outlined.Schedule
                                    ) { minute ->
                                        limits = limits.copy(school = limits.school.copy(startMinute = minute))
                                    }
                                    RowDivider()
                                    OnboardingTimeRow(
                                        title = stringResource(R.string.limits_downtime_to),
                                        minute = limits.school.endMinute,
                                        icon = Icons.Outlined.Schedule
                                    ) { minute ->
                                        limits = limits.copy(school = limits.school.copy(endMinute = minute))
                                    }
                                }
                            }
                            PrimaryButton(
                                stringResource(R.string.parent_personalize_save),
                                onClick = { complete(saveLimits = true) }
                            )
                            CapsuleButton(
                                stringResource(R.string.parent_personalize_skip),
                                onClick = { complete(saveLimits = false) },
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                    }
                }
            }
            if (onWipe != null) {
                Spacer(Modifier.height(8.dp))
                WipeEscape(onWipe)
            }
        }
    }
}

@Composable
private fun OnboardingTimeRow(
    title: String,
    minute: Int,
    icon: ImageVector,
    onChange: (Int) -> Unit
) {
    val context = LocalContext.current
    GroupRow(
        title = title,
        icon = icon,
        value = formatClock(minute),
        showChevron = true,
        onClick = {
            TimePickerDialog(
                context,
                { _, hour, min -> onChange(hour * 60 + min) },
                minute / 60,
                minute % 60,
                true
            ).show()
        }
    )
}

/** Existing paired parent: Google first, then the same profile onboarding, never another QR pairing. */
@Composable
fun ParentAccessGate(actions: AppActions) {
    val context = LocalContext.current
    remember {
        ParentAccount.load(context)
        ParentProfile.load(context)
    }
    val account by ParentAccount.status.collectAsStateWithLifecycle()
    if (account.signedIn) {
        ParentProfileOnboarding(onWipe = actions::wipeAllData)
    } else {
        ScreenBackground {
            Column(
                Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 32.dp)
                    .widthIn(max = 640.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(24.dp)
            ) {
                ParentGoogleSignInCard(existingUser = true)
                WipeEscape(actions::wipeAllData)
            }
        }
    }
}

@Composable
private fun WipeEscape(onWipe: () -> Unit) {
    var confirm by rememberSaveable { mutableStateOf(false) }
    CapsuleButton(
        stringResource(R.string.parent_gate_wipe),
        onClick = { confirm = true },
        modifier = Modifier.fillMaxWidth()
    )
    if (confirm) {
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text(stringResource(R.string.parent_gate_wipe_title)) },
            text = { Text(stringResource(R.string.parent_gate_wipe_body)) },
            confirmButton = {
                TextButton(onClick = {
                    confirm = false
                    onWipe()
                }) { Text(stringResource(R.string.wipe_confirm), color = Sf.colors.serious) }
            },
            dismissButton = {
                TextButton(onClick = { confirm = false }) { Text(stringResource(R.string.action_cancel)) }
            }
        )
    }
}
