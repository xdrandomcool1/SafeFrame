package com.childsafety.engine.ui.pairing

import android.app.Activity
import android.app.TimePickerDialog
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Bedtime
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.PhoneAndroid
import androidx.compose.material.icons.outlined.QrCodeScanner
import androidx.compose.material.icons.outlined.School
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.credentials.exceptions.GetCredentialException
import androidx.credentials.exceptions.NoCredentialException
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.childsafety.engine.R
import com.childsafety.engine.core.sync.RelayException
import com.childsafety.engine.family.DeviceRole
import com.childsafety.engine.family.FamilyStore
import com.childsafety.engine.family.Limits
import com.childsafety.engine.sync.FamilyActions
import com.childsafety.engine.sync.GoogleSignInErrors
import com.childsafety.engine.sync.ParentAccount
import com.childsafety.engine.sync.ParentProfile
import com.childsafety.engine.ui.AppActions
import com.childsafety.engine.ui.components.ArchStage
import com.childsafety.engine.ui.components.DustMode
import com.childsafety.engine.ui.components.FactDivider
import com.childsafety.engine.ui.components.FactRow
import com.childsafety.engine.ui.components.InsetGroup
import com.childsafety.engine.ui.components.PrimaryButton
import com.childsafety.engine.ui.components.RowDivider
import com.childsafety.engine.ui.components.SandDust
import com.childsafety.engine.ui.components.SecondaryButton
import com.childsafety.engine.ui.components.SettlingDots
import com.childsafety.engine.ui.components.SetupPage
import com.childsafety.engine.ui.components.SfTextField
import com.childsafety.engine.ui.components.ShieldMark
import com.childsafety.engine.ui.components.SurfaceCard
import com.childsafety.engine.ui.components.ToggleRow
import com.childsafety.engine.ui.components.entrance
import com.childsafety.engine.ui.components.rememberReduceMotion
import com.childsafety.engine.ui.formatClock
import com.childsafety.engine.ui.formatMinutes
import com.childsafety.engine.ui.onboarding.AppIconBadge
import com.childsafety.engine.ui.theme.ScreenBackground
import com.childsafety.engine.ui.theme.Sf
import com.childsafety.engine.ui.theme.SfPalette
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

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
    modifier: Modifier = Modifier,
    /** False when a progress bar above the page already took the status bar. */
    statusBar: Boolean = true,
    /** Quiet extra under the facts (the wipe escape of an existing parent, a close button). */
    extra: (@Composable ColumnScope.() -> Unit)? = null
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val status by ParentAccount.status.collectAsStateWithLifecycle()
    // Not saved: the running sign-in does not survive a recreated activity, so a saved `true` would
    // leave the button disabled for good.
    var busy by remember { mutableStateOf(false) }
    var errorRes by rememberSaveable { mutableStateOf<Int?>(null) }
    var errorDetail by rememberSaveable { mutableStateOf<String?>(null) }

    SetupPage(
        title = stringResource(R.string.parent_google_title),
        body = stringResource(if (existingUser) R.string.parent_google_existing_body else R.string.parent_google_body),
        modifier = modifier,
        statusBar = statusBar,
        top = {
            Box(Modifier.entrance()) { AppIconBadge(DeviceRole.PARENT, 72.dp) }
            Spacer(Modifier.height(22.dp))
        },
        bottom = {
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
        }
    ) {
        InsetGroup {
            if (existingUser) {
                FactRow(Icons.Outlined.CheckCircle, stringResource(R.string.parent_google_fact_kept), tint = Sf.colors.ok)
            } else {
                FactRow(Icons.Outlined.PhoneAndroid, stringResource(R.string.parent_google_fact_child))
                FactDivider()
                FactRow(Icons.Outlined.QrCodeScanner, stringResource(R.string.parent_google_fact_next))
            }
        }
        if (busy) SettlingDots(Modifier.align(Alignment.CenterHorizontally))
        if (status.signedIn) {
            Text(
                stringResource(R.string.parent_google_success),
                style = MaterialTheme.typography.bodyMedium,
                color = Sf.colors.ok
            )
        }
        if (!ParentAccount.isConfigured && !status.signedIn) {
            Text(
                stringResource(R.string.parent_google_config_error),
                style = MaterialTheme.typography.bodyMedium,
                color = Sf.colors.attention
            )
        }
        errorRes?.let {
            Text(
                stringResource(it),
                style = MaterialTheme.typography.bodyMedium,
                color = Sf.colors.attention,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
            )
            errorDetail?.let { detail ->
                Spacer(Modifier.height(6.dp))
                Text(
                    stringResource(R.string.google_err_detail, detail),
                    style = MaterialTheme.typography.bodySmall,
                    color = Sf.colors.muted
                )
            }
        }
        extra?.invoke(this)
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

    val reduce = rememberReduceMotion()
    ScreenBackground {
        AnimatedContent(
            targetState = step,
            transitionSpec = { fadeIn(tween(if (reduce) 150 else 320)) togetherWith fadeOut(tween(150)) },
            label = "parent-profile-onboarding"
        ) { current ->
            when (current) {
                ProfileStep.NAME -> SetupPage(
                    title = stringResource(R.string.parent_name_title),
                    body = stringResource(R.string.parent_name_body),
                    bottom = {
                        PrimaryButton(stringResource(R.string.action_continue), enabled = name.isNotBlank(), onClick = ::saveName)
                    }
                ) {
                    SfTextField(
                        value = name,
                        onValueChange = { name = it.take(30) },
                        hint = stringResource(R.string.parent_name_hint),
                        modifier = Modifier.fillMaxWidth().entrance(),
                        textStyle = MaterialTheme.typography.titleLarge,
                        keyboardOptions = KeyboardOptions(
                            capitalization = KeyboardCapitalization.Words,
                            imeAction = ImeAction.Done
                        ),
                        keyboardActions = KeyboardActions(onDone = { if (name.isNotBlank()) saveName() })
                    )
                    if (onWipe != null) {
                        Spacer(Modifier.height(28.dp))
                        WipeEscape(onWipe)
                    }
                }

                ProfileStep.WELCOME -> SetupPage(
                    title = stringResource(R.string.parent_welcome_title, profile.name),
                    body = stringResource(R.string.parent_welcome_body),
                    top = {
                        // The arch of the first screen again, now with the shield standing in it.
                        Box(Modifier.fillMaxWidth().height(330.dp), contentAlignment = Alignment.BottomCenter) {
                            ArchStage(width = 220.dp, warm = true) {
                                ShieldMark(Modifier.padding(bottom = 26.dp).size(width = 78.dp, height = 88.dp), color = SfPalette.Ink)
                            }
                            SandDust(
                                Modifier.fillMaxSize(),
                                mode = DustMode.BEAM,
                                count = 38,
                                durationMs = 4_200L
                            )
                        }
                        Spacer(Modifier.height(26.dp))
                    },
                    bottom = {
                        PrimaryButton(stringResource(R.string.parent_welcome_cta), onClick = { step = ProfileStep.PERSONALIZE })
                    }
                )

                ProfileStep.PERSONALIZE -> SetupPage(
                    title = stringResource(R.string.parent_personalize_title),
                    body = stringResource(R.string.parent_personalize_body),
                    bottom = {
                        PrimaryButton(stringResource(R.string.parent_personalize_save), onClick = { complete(saveLimits = true) })
                        SecondaryButton(
                            stringResource(R.string.parent_personalize_skip),
                            onClick = { complete(saveLimits = false) },
                            color = Sf.colors.secondary
                        )
                    }
                ) {
                    SurfaceCard(paper = true) {
                        Text(stringResource(R.string.parent_personalize_daily), style = MaterialTheme.typography.titleSmall, color = Sf.colors.secondary)
                        Spacer(Modifier.height(4.dp))
                        Text(
                            if (limits.dailyLimitMinutes == 0) stringResource(R.string.limits_none)
                            else formatMinutes(limits.dailyLimitMinutes),
                            style = MaterialTheme.typography.displaySmall,
                            color = Sf.colors.ink
                        )
                        Spacer(Modifier.height(8.dp))
                        Slider(
                            value = limits.dailyLimitMinutes.toFloat(),
                            onValueChange = { value ->
                                val minutes = (value.roundToInt() / 15 * 15)
                                    .coerceIn(0, Limits.MAX_LIMIT_MINUTES)
                                limits = limits.copy(dailyLimitMinutes = minutes)
                            },
                            valueRange = 0f..Limits.MAX_LIMIT_MINUTES.toFloat(),
                            steps = Limits.MAX_LIMIT_MINUTES / 15 - 1,
                            // The 15-minute stops are felt in the number; dots on the track are noise.
                            colors = SliderDefaults.colors(
                                thumbColor = SfPalette.TerraButton, activeTrackColor = SfPalette.TerraButton,
                                inactiveTrackColor = Sf.colors.separator,
                                activeTickColor = Color.Transparent, inactiveTickColor = Color.Transparent
                            )
                        )
                    }
                    Spacer(Modifier.height(14.dp))
                    InsetGroup {
                        ToggleRow(
                            title = stringResource(R.string.limits_downtime_title),
                            icon = Icons.Outlined.Bedtime,
                            checked = limits.downtime.enabled,
                            onCheckedChange = { enabled ->
                                limits = limits.copy(downtime = limits.downtime.copy(enabled = enabled))
                            }
                        )
                        if (limits.downtime.enabled) {
                            OnboardingTimes(
                                limits.downtime.startMinute, limits.downtime.endMinute,
                                onStart = { limits = limits.copy(downtime = limits.downtime.copy(startMinute = it)) },
                                onEnd = { limits = limits.copy(downtime = limits.downtime.copy(endMinute = it)) }
                            )
                        }
                        RowDivider()
                        ToggleRow(
                            title = stringResource(R.string.school101_toggle),
                            icon = Icons.Outlined.School,
                            checked = limits.school.enabled,
                            onCheckedChange = { enabled ->
                                limits = limits.copy(school = limits.school.copy(enabled = enabled))
                            }
                        )
                        if (limits.school.enabled) {
                            OnboardingTimes(
                                limits.school.startMinute, limits.school.endMinute,
                                onStart = { limits = limits.copy(school = limits.school.copy(startMinute = it)) },
                                onEnd = { limits = limits.copy(school = limits.school.copy(endMinute = it)) }
                            )
                        }
                    }
                }
            }
        }
    }
}

/** From / to, side by side under the switch they belong to. */
@Composable
private fun OnboardingTimes(start: Int, end: Int, onStart: (Int) -> Unit, onEnd: (Int) -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(start = 68.dp, end = Sf.rowPadding, bottom = 14.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        OnboardingTime(stringResource(R.string.limits_downtime_from), start, Modifier.weight(1f), onStart)
        OnboardingTime(stringResource(R.string.limits_downtime_to), end, Modifier.weight(1f), onEnd)
    }
}

@Composable
private fun OnboardingTime(title: String, minute: Int, modifier: Modifier, onChange: (Int) -> Unit) {
    val context = LocalContext.current
    Column(
        modifier
            .clip(RoundedCornerShape(16.dp))
            .background(Sf.colors.raised)
            .clickable(role = Role.Button) {
                TimePickerDialog(
                    context,
                    { _, hour, min -> onChange(hour * 60 + min) },
                    minute / 60,
                    minute % 60,
                    true
                ).show()
            }
            .padding(horizontal = 14.dp, vertical = 9.dp)
    ) {
        Text(title, style = MaterialTheme.typography.bodySmall, color = Sf.colors.secondary)
        Text(formatClock(minute), style = MaterialTheme.typography.titleMedium, color = Sf.colors.ink)
    }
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
            ParentGoogleSignInCard(existingUser = true, extra = {
                Spacer(Modifier.height(12.dp))
                WipeEscape(actions::wipeAllData)
            })
        }
    }
}

@Composable
private fun WipeEscape(onWipe: () -> Unit) {
    var confirm by rememberSaveable { mutableStateOf(false) }
    // A way out, not a choice of this page: quiet text, never next to the primary action.
    SecondaryButton(stringResource(R.string.parent_gate_wipe), onClick = { confirm = true }, color = Sf.colors.muted)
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
