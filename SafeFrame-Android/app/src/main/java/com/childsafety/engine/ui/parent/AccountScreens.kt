package com.childsafety.engine.ui.parent

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.text.format.DateUtils
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CloudDone
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.Logout
import androidx.compose.material.icons.outlined.Person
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.NoCredentialException
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.childsafety.engine.R
import com.childsafety.engine.core.crypto.FamilyBackup
import com.childsafety.engine.core.sync.RelayException
import com.childsafety.engine.sync.ParentAccount
import com.childsafety.engine.ui.components.CapsuleButton
import com.childsafety.engine.ui.components.GroupRow
import com.childsafety.engine.ui.components.InsetGroup
import com.childsafety.engine.ui.components.PrimaryButton
import com.childsafety.engine.ui.components.RowDivider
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

/** What went wrong, in words a parent can act on; null = the user just closed the picker. */
@Composable
private fun accountError(e: Throwable?): String? = when {
    e == null || e is GetCredentialCancellationException -> null
    e is NoCredentialException -> stringResource(R.string.account_err_no_google)
    e is FamilyBackup.WrongCode -> stringResource(R.string.account_err_code)
    e is RelayException && e.code == "accounts_disabled" -> stringResource(R.string.account_err_disabled)
    e is RelayException && e.code == "bad_id_token" -> stringResource(R.string.account_err_google)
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

    InsetGroup(header = stringResource(R.string.account_header), footer = stringResource(R.string.account_footer)) {
        if (!status.signedIn) {
            GroupRow(
                title = stringResource(R.string.account_sign_in),
                subtitle = stringResource(R.string.account_sign_in_sub),
                icon = Icons.Outlined.Person, showChevron = !busy,
                onClick = if (busy) null else ({
                    run {
                        val activity = requireNotNull(context.activity())
                        ParentAccount.signIn(context, ParentAccount.googleIdToken(activity))
                        onShowCode(ParentAccount.enableBackup(context))
                    }
                }),
                trailing = { if (busy) com.childsafety.engine.ui.components.SettlingDots(Modifier.padding(start = 8.dp)) }
            )
        } else {
            GroupRow(
                title = stringResource(R.string.account_backup_on),
                subtitle = if (status.backupAt > 0) DateUtils.getRelativeTimeSpanString(status.backupAt).toString() else null,
                icon = Icons.Outlined.CloudDone
            )
            RowDivider()
            GroupRow(
                title = stringResource(R.string.account_new_code), icon = Icons.Outlined.Key, showChevron = true,
                // 2.18.0: a child added after a 2.17 backup could not be sealed without the code.
                subtitle = if (status.needsNewCode) stringResource(R.string.kids18_backup_needs_code) else null,
                iconTint = if (status.needsNewCode) Sf.colors.attention else null,
                onClick = if (busy) null else ({ run { onShowCode(ParentAccount.enableBackup(context)) } })
            )
            RowDivider()
            GroupRow(
                title = stringResource(R.string.account_sign_out), icon = Icons.Outlined.Logout, iconTint = Sf.colors.serious,
                titleColor = Sf.colors.serious,
                onClick = if (busy) null else ({ run { ParentAccount.signOut(context) } })
            )
        }
        accountError(error)?.let {
            Text(it, style = MaterialTheme.typography.bodySmall, color = Sf.colors.attention, modifier = Modifier.padding(16.dp))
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
            Text(stringResource(R.string.account_code_title), style = MaterialTheme.typography.displaySmall.copy(fontSize = 30.sp, fontWeight = FontWeight.Medium), color = Sf.colors.ink)
            Spacer(Modifier.height(10.dp))
            Text(stringResource(R.string.account_code_body), style = MaterialTheme.typography.bodyLarge, color = Sf.text75)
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
    LaunchedEffect(error) { if (error != null && error !is GetCredentialCancellationException) haptics.reject() }

    fun run(block: suspend () -> Unit) = scope.launch {
        busy = true; error = null
        runCatching { block() }.onFailure { error = it }
        busy = false
    }

    Column(Modifier.fillMaxSize().padding(horizontal = 20.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Spacer(Modifier.height(24.dp))
        Text(stringResource(R.string.restore_title), style = MaterialTheme.typography.displaySmall.copy(fontSize = 32.sp, fontWeight = FontWeight.Medium), color = Sf.colors.ink)
        val list = backups
        when {
            list == null -> {
                Text(stringResource(R.string.restore_body), style = MaterialTheme.typography.bodyLarge.copy(fontSize = 17.sp), color = Sf.text75)
                PrimaryButton(stringResource(R.string.account_sign_in), enabled = !busy, onClick = {
                    run {
                        val activity = requireNotNull(context.activity())
                        ParentAccount.signIn(context, ParentAccount.googleIdToken(activity))
                        backups = ParentAccount.backups()
                    }
                })
            }
            list.isEmpty() -> {
                Text(stringResource(R.string.restore_none), style = MaterialTheme.typography.bodyLarge.copy(fontSize = 17.sp), color = Sf.text75)
            }
            else -> {
                Text(stringResource(R.string.restore_code_body), style = MaterialTheme.typography.bodyLarge.copy(fontSize = 17.sp), color = Sf.text75)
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
                PrimaryButton(stringResource(R.string.restore_cta), enabled = !busy && FamilyBackup.normalize(code) != null, onClick = {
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
        CapsuleButton(stringResource(R.string.restore_cancel), onClick = onCancel, modifier = Modifier.fillMaxWidth())
        Spacer(Modifier.height(24.dp))
    }
}
