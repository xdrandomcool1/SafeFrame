package com.childsafety.engine.ui.parent

import com.childsafety.engine.ui.theme.surface
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.size
import androidx.compose.ui.unit.sp
import com.childsafety.engine.R
import com.childsafety.engine.ui.AppActions
import com.childsafety.engine.ui.PinCheck
import com.childsafety.engine.ui.components.BottomActions
import com.childsafety.engine.ui.components.PIN_LENGTH
import com.childsafety.engine.ui.components.Page
import com.childsafety.engine.ui.components.PinPad
import com.childsafety.engine.ui.components.PrimaryButton
import com.childsafety.engine.ui.components.SecondaryButton
import com.childsafety.engine.ui.theme.Sf
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * PIN gate for the parent view on the child's phone. Lockout comes from ParentalSecurityManager.
 * [onRecoveredWithNewPin]: where to go after "forgot PIN" → recovery code → new PIN (default: as
 * if unlocked); the pairing screen uses it so a recovered PIN is not asked to be changed twice.
 */
@Composable
fun ParentUnlockScreen(actions: AppActions, onUnlocked: () -> Unit, onCancel: () -> Unit, onRecoveredWithNewPin: (() -> Unit)? = null) {
    // 4.0.8: the PIN digits stay in plain remember, never in saved state (the Bundle would keep
    // them in plaintext). Same pattern as the pairing screen's PIN field.
    var entered by remember { mutableStateOf("") }
    var message by rememberSaveable { mutableStateOf<String?>(null) }
    var lockedFor by rememberSaveable { mutableStateOf(0L) }
    var recovery by rememberSaveable { mutableStateOf(false) }
    var newPinAfterRecovery by rememberSaveable { mutableStateOf(false) }
    // Rejected attempts, for the pad's shake (the message alone can repeat unchanged).
    var rejected by rememberSaveable { mutableIntStateOf(0) }
    val wrong = stringResource(R.string.pin_wrong)
    val scope = rememberCoroutineScope()

    if (newPinAfterRecovery) {
        ChangePinScreen(actions, onDone = onRecoveredWithNewPin ?: onUnlocked, backLabel = null)
        return
    }
    if (recovery) {
        RecoveryScreen(actions, onRecovered = { newPinAfterRecovery = true }, onCancel = { recovery = false })
        return
    }

    LaunchedEffect(lockedFor) {
        while (lockedFor > 0) { delay(1000); lockedFor-- }
    }
    LaunchedEffect(entered) {
        if (entered.length < PIN_LENGTH) return@LaunchedEffect
        val pin = entered
        scope.launch {
            when (val result = actions.checkPin(pin)) {
                PinCheck.Ok -> onUnlocked()
                PinCheck.Wrong -> { message = wrong; entered = ""; rejected++ }
                is PinCheck.Locked -> { lockedFor = result.seconds; entered = ""; rejected++ }
            }
        }
    }

    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        Spacer(Modifier.height(40.dp))
        // 2.16: the shield over a tight headline that rises in.
        com.childsafety.engine.ui.components.ShieldMark(
            Modifier.align(androidx.compose.ui.Alignment.CenterHorizontally).size(width = 26.dp, height = 29.dp),
            color = com.childsafety.engine.ui.theme.SfPalette.Sand
        )
        Spacer(Modifier.height(16.dp))
        com.childsafety.engine.ui.components.RevealHeadline(
            stringResource(R.string.parent_mode_title),
            style = MaterialTheme.typography.displaySmall.copy(fontSize = 34.sp, lineHeight = 37.sp),
            color = Sf.colors.ink,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(Modifier.weight(1f))
        PinPad(
            title = stringResource(R.string.pin_enter),
            entered = entered,
            onChange = { entered = it; message = null },
            message = if (lockedFor > 0) stringResource(R.string.pin_locked, lockedFor) else message,
            messageIsError = lockedFor > 0 || message != null,
            enabled = lockedFor == 0L,
            errorCount = rejected
        )
        Spacer(Modifier.height(8.dp))
        BottomActions {
            SecondaryButton(stringResource(R.string.pin_forgot), { recovery = true })
            SecondaryButton(stringResource(R.string.action_cancel), onCancel, color = Sf.colors.secondary)
        }
    }
}

@Composable
private fun RecoveryScreen(actions: AppActions, onRecovered: () -> Unit, onCancel: () -> Unit) {
    // 4.0.8: the recovery code is sensitive – plain remember, never saved state.
    var code by remember { mutableStateOf("") }
    var failed by rememberSaveable { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    Column(Modifier.fillMaxSize()) {
        Page(
            title = stringResource(R.string.recovery_title),
            subtitle = stringResource(R.string.recovery_body),
            backLabel = stringResource(R.string.action_back),
            onBack = onCancel,
            modifier = Modifier.weight(1f)
        ) {
            OutlinedTextField(
                value = code,
                onValueChange = { code = it.uppercase().take(14); failed = false },
                label = { Text(stringResource(R.string.recovery_label)) },
                singleLine = true,
                isError = failed,
                supportingText = if (failed) ({ Text(stringResource(R.string.recovery_wrong)) }) else null,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters),
                modifier = Modifier.fillMaxWidth()
            )
        }
        BottomActions {
            PrimaryButton(stringResource(R.string.action_continue), {
                scope.launch { if (actions.checkRecoveryCode(code)) onRecovered() else failed = true }
            }, enabled = com.childsafety.engine.core.crypto.RecoveryCodeCrypto.isComplete(code))
        }
    }
}

/** New PIN -> confirm -> show the new recovery code. */
@Composable
fun ChangePinScreen(actions: AppActions, onDone: () -> Unit, backLabel: String?) {
    // 4.0.8: PIN digits and the recovery code stay in plain remember, never in saved state.
    var first by remember { mutableStateOf<String?>(null) }
    var entered by remember { mutableStateOf("") }
    var mismatch by rememberSaveable { mutableStateOf(false) }
    var mismatches by rememberSaveable { mutableIntStateOf(0) }
    var newCode by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    val code = newCode
    if (code != null) {
        Column(Modifier.fillMaxSize()) {
            Page(
                title = stringResource(R.string.onb_recovery_title),
                subtitle = stringResource(R.string.onb_recovery_body),
                modifier = Modifier.weight(1f)
            ) {
                Text(
                    code,
                    fontSize = 32.sp,
                    letterSpacing = 4.sp,
                    color = Sf.colors.ink,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth().surface(Sf.groupShape).padding(vertical = 24.dp)
                )
            }
            BottomActions { PrimaryButton(stringResource(R.string.onb_recovery_cta), onDone) }
        }
        return
    }

    LaunchedEffect(entered) {
        if (entered.length < PIN_LENGTH) return@LaunchedEffect
        val f = first
        when {
            f == null -> { first = entered; entered = ""; mismatch = false }
            f == entered -> scope.launch { newCode = actions.setPin(entered) ?: run { first = null; entered = ""; null } }
            else -> { first = null; entered = ""; mismatch = true; mismatches++ }
        }
    }
    Column(Modifier.fillMaxSize()) {
        Page(
            title = stringResource(R.string.change_pin_title),
            backLabel = backLabel,
            onBack = if (backLabel != null) onDone else null,
            modifier = Modifier.weight(1f)
        ) {
            Spacer(Modifier.height(24.dp))
            PinPad(
                title = stringResource(if (first == null) R.string.pin_new else R.string.pin_confirm),
                entered = entered,
                onChange = { entered = it },
                message = if (mismatch) stringResource(R.string.pin_mismatch) else null,
                messageIsError = mismatch,
                errorCount = mismatches
            )
        }
    }
}
