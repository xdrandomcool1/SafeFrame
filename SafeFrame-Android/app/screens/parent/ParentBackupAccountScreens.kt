package com.childsafety.engine.ui.parent

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.text.format.DateUtils
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CloudDone
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.Logout
import androidx.compose.material.ripple.rememberRipple
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.credentials.exceptions.GetCredentialException
import androidx.credentials.exceptions.NoCredentialException
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.childsafety.engine.R
import com.childsafety.engine.core.crypto.FamilyBackup
import com.childsafety.engine.core.sync.RelayException
import com.childsafety.engine.sync.GoogleSignInErrors
import com.childsafety.engine.sync.ParentAccount
import com.childsafety.engine.ui.components.CapsuleButton
import com.childsafety.engine.ui.components.GroupRow
import com.childsafety.engine.ui.components.InsetGroup
import com.childsafety.engine.ui.components.PrimaryButton
import com.childsafety.engine.ui.components.RowDivider
import com.childsafety.engine.ui.components.pressScale
import com.childsafety.engine.ui.rememberHaptics
import com.childsafety.engine.ui.theme.ScreenBackground
import com.childsafety.engine.ui.theme.Sf
import com.childsafety.engine.ui.theme.SfPalette
import com.childsafety.engine.ui.theme.surface
import kotlinx.coroutines.launch

private fun Context.activity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.activity()
    else -> null
}

/** The official Google "G" mark, shown at its native colors and aspect ratio. */
@Composable
private fun GoogleLogo(modifier: Modifier = Modifier) {
    val desc = stringResource(R.string.google_logo_content_desc)
    Image(
        painter = painterResource(R.drawable.sf_ic_google_g),
        contentDescription = desc,
        modifier = modifier.semantics { contentDescription = desc }
    )
}

/**
 * A button that carries the Google "G" logo next to a label, in the forest design system.
 * Used on the restore screen where the Google sign-in is the primary action.
 * The logo is the official four-color mark; the button surface follows the app theme
 * so it stays readable in both light and dark.
 */
@Composable
private fun GoogleSignInButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true
) {
    val haptics = rememberHaptics()
    val interaction = remember { MutableInteractionSource() }
    val onPaper = !Sf.colors.isDark
    val bg = if (onPaper) SfPalette.Card else SfPalette.Raised
    val fg = Sf.colors.ink
    val borderColor = if (onPaper) Color(0x332E3A2F) else SfPalette.Line2
    val buttonDesc = stringResource(R.string.google_sign_in_button_desc)
    Row(
        modifier
            .fillMaxWidth()
            .heightIn(min = 54.dp)
            .then(if (enabled) Modifier.pressScale(interaction, 0.97f) else Modifier)
            .clip(Sf.buttonShape)
            .background(bg)
            .border(1.dp, borderColor, Sf.buttonShape)
            .then(
                if (enabled) Modifier.clickable(
                    interaction,
                    rememberRipple(),
                    enabled = true,
                    role = Role.Button
                ) { haptics.tap(); onClick() }
                else Modifier
            )
            .semantics { contentDescription = buttonDesc }
            .padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically
    ) {
        GoogleLogo(Modifier.size(20.dp))
        Spacer(Modifier.width(10.dp))
        Text(
            text,
            style = MaterialTheme.typography.labelLarge,
            color = if (enabled) fg else Sf.colors.muted,
            textAlign = TextAlign.Center,
            maxLines = 1
        )
    }
}

/** What went wrong, in words a parent can act on; null = the user just closed the picker. */
@Composable
private fun accountError(e: Throwable?): String? = when {
    e == null || GoogleSignInErrors.closedByUser(e) -> null
    e is NoCredentialException -> stringResource(R.string.google_err_no_account)
    e is GetCredentialException -> stringResource(R.string.google_err_failed) + " " + stringResource(R.string.google_err_detail, GoogleSignInErrors.detail(e).orEmpty())
    e is FamilyBackup.WrongCode -> stringResource(R.string.google_err_code_wrong)
    e is RelayException && e.code == "accounts_disabled" -> stringResource(R.string.google_err_disabled)
    e is RelayException && e.code == "bad_id_token" -> stringResource(R.string.google_err_failed)
    e is RelayException && e.code == "rate_limited" -> stringResource(R.string.pairing_err_rate)
    e is RelayException && e.code == "too_many_children" -> stringResource(R.string.kids18_full, com.childsafety.engine.core.sync.Household.MAX_CHILDREN)
    else -> stringResource(R.string.pairing_failed)
}

/** Settings → "Fiók és mentés" on the parent's phone. */
@Composable
fun AccountSection(onShowCode: (String) -> Unit) {
    if (!ParentAccount.isConfigured) return
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    LaunchedEffect(Unit) { ParentAccount.load(context) }
    val status by ParentAccount.status.collectAsStateWithLifecycle()
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<Throwable?>(null) }

    fun run(block: suspend () -> Unit) = scope.launch {
        busy = true; error = null
        runCatching { block() }.onFailure { error = it }
        busy = false
    }

    Column {
        // Plain-language explainer above the group: what this is, and what it is not.
        Text(
            stringResource(R.string.google_account_badges),
            style = MaterialTheme.typography.labelMedium,
            color = SfPalette.Primary,
            modifier = Modifier.padding(start = 10.dp, bottom = 4.dp)
        )
        Text(
            stringResource(R.string.google_account_explainer),
            style = MaterialTheme.typography.bodyMedium,
            color = Sf.text75,
            modifier = Modifier.padding(start = 10.dp, end = 10.dp, bottom = 10.dp)
        )
        InsetGroup(header = stringResource(R.string.google_account_header)) {
            if (!status.signedIn) {
                GroupRow(
                    title = stringResource(R.string.google_sign_in_title),
                    subtitle = stringResource(R.string.google_sign_in_sub),
                    leading = { GoogleLogo(Modifier.size(24.dp)) },
                    showChevron = !busy,
                    onClick = if (busy) null else ({
                        run {
                            val activity = requireNotNull(context.activity())
                            ParentAccount.signIn(context, ParentAccount.googleIdToken(activity))
                        }
                    }),
                    trailing = { if (busy) com.childsafety.engine.ui.components.SettlingDots(Modifier.padding(start = 8.dp)) }
                )
            } else {
                GroupRow(
                    title = stringResource(if (status.backupAt == 0L) R.string.google_backup_enable else R.string.google_backup_on),
                    subtitle = when {
                        status.backupAt == 0L -> stringResource(R.string.google_backup_off_sub)
                        else -> DateUtils.getRelativeTimeSpanString(status.backupAt).toString()
                    },
                    leading = { GoogleLogo(Modifier.size(24.dp)) },
                    showChevron = status.backupAt == 0L && !busy,
                    onClick = if (status.backupAt == 0L && !busy) ({
                        run { onShowCode(ParentAccount.enableBackup(context)) }
                    }) else null
                )
                if (status.backupAt > 0L) {
                    RowDivider()
                    GroupRow(
                        title = stringResource(R.string.google_new_code), icon = Icons.Outlined.Key, showChevron = true,
                        // 2.18.0: a child added after a 2.17 backup could not be sealed without the code.
                        subtitle = if (status.needsNewCode) stringResource(R.string.kids18_backup_needs_code) else null,
                        iconTint = if (status.needsNewCode) Sf.colors.attention else null,
                        onClick = if (busy) null else ({ run { onShowCode(ParentAccount.enableBackup(context)) } })
                    )
                }
                RowDivider()
                GroupRow(
                    title = stringResource(R.string.google_sign_out), icon = Icons.Outlined.Logout, iconTint = Sf.colors.serious,
                    titleColor = Sf.colors.serious,
                    onClick = if (busy) null else ({ run { ParentAccount.signOut(context) } })
                )
            }
            accountError(error)?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = Sf.colors.attention, modifier = Modifier.padding(16.dp))
            }
        }
    }
}

/** The restore code, shown once after turning the backup on. */
@Composable
fun BackupCodeScreen(code: String, onDone: () -> Unit) {
    var saved by rememberSaveable { mutableStateOf(false) }
    val haptics = rememberHaptics()
    LaunchedEffect(Unit) { haptics.success() }
    ScreenBackground {
        Column(Modifier.fillMaxSize().statusBarsPadding().verticalScroll(rememberScrollState()).padding(20.dp)) {
            Spacer(Modifier.height(24.dp))
            Text(stringResource(R.string.google_code_title), style = MaterialTheme.typography.displaySmall.copy(fontSize = 30.sp, fontWeight = FontWeight.Medium), color = Sf.colors.ink)
            Spacer(Modifier.height(10.dp))
            Text(stringResource(R.string.google_code_body), style = MaterialTheme.typography.bodyLarge, color = Sf.text75)
            Spacer(Modifier.height(24.dp))
            Text(
                code, fontSize = 30.sp, letterSpacing = 3.sp, fontFamily = com.childsafety.engine.ui.theme.SfSans, fontWeight = FontWeight.Medium,
                color = Sf.colors.ink, textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().surface(Sf.groupShape).border(1.dp, SfPalette.Primary, Sf.groupShape).padding(vertical = 26.dp)
            )
            Spacer(Modifier.height(16.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(saved, onCheckedChange = { saved = it; if (it) haptics.confirm() }, colors = CheckboxDefaults.colors(checkedColor = SfPalette.Primary, checkmarkColor = SfPalette.OnPrimary))
                Text(stringResource(R.string.onb2_recovery_check), style = MaterialTheme.typography.bodyLarge, color = Sf.colors.ink)
            }
            Spacer(Modifier.height(24.dp))
            PrimaryButton(stringResource(R.string.done), onClick = onDone, enabled = saved)
        }
    }
}

/**
 * Onboarding on a new parent phone: sign in with Google, type the restore code, and the family is
 * back (the relay swaps the old phone out). Pairing again is not needed.
 * The screen walks through the two steps in plain language: pick the Google account, then enter
 * the code from the old phone.
 */
@Composable
fun RestoreScreen(onRestored: () -> Unit, onCancel: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val haptics = rememberHaptics()
    var backups by remember { mutableStateOf<List<ParentAccount.Backup>?>(null) }
    var code by rememberSaveable { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<Throwable?>(null) }
    LaunchedEffect(error) { if (error?.let { !GoogleSignInErrors.closedByUser(it) } == true) haptics.reject() }

    fun run(block: suspend () -> Unit) = scope.launch {
        busy = true; error = null
        runCatching { block() }.onFailure { error = it }
        busy = false
    }

    Column(Modifier.fillMaxSize().padding(horizontal = 20.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Spacer(Modifier.height(24.dp))
        Text(stringResource(R.string.google_restore_title), style = MaterialTheme.typography.displaySmall.copy(fontSize = 32.sp, fontWeight = FontWeight.Medium), color = Sf.colors.ink)
        Text(stringResource(R.string.google_restore_intro), style = MaterialTheme.typography.bodyLarge.copy(fontSize = 17.sp), color = Sf.text75)
        val list = backups
        when {
            list == null -> {
                // Step 1: choose the Google account.
                Text(stringResource(R.string.google_restore_step1_title), style = MaterialTheme.typography.titleMedium, color = Sf.colors.ink)
                Text(stringResource(R.string.google_restore_step1_body), style = MaterialTheme.typography.bodyMedium, color = Sf.text75)
                GoogleSignInButton(
                    text = stringResource(R.string.google_sign_in_cta),
                    enabled = !busy,
                    onClick = {
                        run {
                            val activity = requireNotNull(context.activity())
                            ParentAccount.signIn(context, ParentAccount.googleIdToken(activity))
                            backups = ParentAccount.backups()
                        }
                    }
                )
            }
            list.isEmpty() -> {
                Text(stringResource(R.string.google_restore_none), style = MaterialTheme.typography.bodyLarge.copy(fontSize = 17.sp), color = Sf.text75)
            }
            else -> {
                // Step 2: enter the restore code from the old phone.
                Text(stringResource(R.string.google_restore_step2_title), style = MaterialTheme.typography.titleMedium, color = Sf.colors.ink)
                Text(stringResource(R.string.google_restore_step2_body), style = MaterialTheme.typography.bodyMedium, color = Sf.text75)
                OutlinedTextField(
                    value = code,
                    onValueChange = { code = it.take(16) },
                    placeholder = { Text("XXXX-XXXX-XXXX", color = Sf.colors.secondary, fontFamily = com.childsafety.engine.ui.theme.SfSans) },
                    singleLine = true,
                    textStyle = MaterialTheme.typography.titleLarge.copy(color = Sf.colors.ink, fontFamily = com.childsafety.engine.ui.theme.SfSans, textAlign = TextAlign.Center),
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters),
                    shape = Sf.buttonShape,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = SfPalette.Primary, unfocusedBorderColor = SfPalette.Ink.copy(alpha = 0.16f),
                        focusedContainerColor = SfPalette.Card, unfocusedContainerColor = SfPalette.Card, cursorColor = Sf.colors.ink
                    ),
                    modifier = Modifier.fillMaxWidth()
                )
                PrimaryButton(stringResource(R.string.google_restore_cta), enabled = !busy && FamilyBackup.normalize(code) != null, onClick = {
                    // 2.18.0: every child's backup the code opens comes back.
                    run {
                        ParentAccount.restore(context, list, code)
                        haptics.success()
                        onRestored()
                    }
                })
            }
        }
        if (busy) com.childsafety.engine.ui.components.SettlingDots(Modifier.align(Alignment.CenterHorizontally))
        accountError(error)?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = Sf.colors.attention) }
        CapsuleButton(stringResource(R.string.google_restore_cancel), onClick = onCancel, modifier = Modifier.fillMaxWidth())
        Spacer(Modifier.height(24.dp))
    }
}
