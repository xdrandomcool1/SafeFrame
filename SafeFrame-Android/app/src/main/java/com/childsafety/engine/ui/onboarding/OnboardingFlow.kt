package com.childsafety.engine.ui.onboarding

import com.childsafety.engine.ui.theme.glass
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.ChildCare
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Keyboard
import androidx.compose.material.icons.outlined.Layers
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.QueryStats
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.childsafety.engine.R
import com.childsafety.engine.ui.theme.SfIcons
import com.childsafety.engine.family.Agreement
import com.childsafety.engine.family.DeviceRole
import com.childsafety.engine.family.FamilyStore
import com.childsafety.engine.ui.AppActions
import com.childsafety.engine.ui.components.BottomActions
import com.childsafety.engine.ui.components.IconTile
import com.childsafety.engine.ui.components.InsetGroup
import com.childsafety.engine.ui.components.PIN_LENGTH
import com.childsafety.engine.ui.components.PinPad
import com.childsafety.engine.ui.components.PrimaryButton
import com.childsafety.engine.ui.components.RowDivider
import com.childsafety.engine.ui.components.SecondaryButton
import com.childsafety.engine.ui.theme.Sf
import kotlinx.coroutines.launch

private enum class Step { WELCOME, PROMISE, ROLE, USAGE, LOCATION, NOTIFICATIONS, OVERLAY, KEYBOARD, PIN, RECOVERY }

@Composable
fun OnboardingFlow(actions: AppActions) {
    var step by rememberSaveable { mutableStateOf(Step.WELCOME) }
    var role by rememberSaveable { mutableStateOf(DeviceRole.CHILD) }
    var childName by rememberSaveable { mutableStateOf("") }
    var recoveryCode by rememberSaveable { mutableStateOf<String?>(null) }
    val permissions by actions.permissions.collectAsStateWithLifecycle()
    val defaultRules = stringArrayResource(R.array.default_agreement_rules).toList()

    val steps = buildList {
        add(Step.WELCOME); add(Step.PROMISE); add(Step.ROLE)
        if (role == DeviceRole.CHILD) { add(Step.USAGE); add(Step.LOCATION) }
        if (Build.VERSION.SDK_INT >= 33) add(Step.NOTIFICATIONS)
        if (role == DeviceRole.CHILD) { add(Step.OVERLAY); add(Step.KEYBOARD) }
        add(Step.PIN); add(Step.RECOVERY)
    }
    fun next() { step = steps.getOrElse(steps.indexOf(step) + 1) { Step.RECOVERY } }
    fun back() { steps.getOrNull(steps.indexOf(step) - 1)?.let { step = it } }
    BackHandler(enabled = step != Step.WELCOME && step != Step.RECOVERY) { back() }

    when (step) {
        Step.WELCOME -> InfoStep(
            icon = Icons.Outlined.Shield,
            title = stringResource(R.string.onb_welcome_title),
            body = stringResource(R.string.onb_welcome_body),
            primary = stringResource(R.string.onb_welcome_cta),
            onPrimary = ::next
        )

        Step.PROMISE -> StepScaffold(
            title = stringResource(R.string.onb_promise_title),
            primary = stringResource(R.string.onb_promise_cta),
            onPrimary = ::next
        ) {
            InsetGroup(header = stringResource(R.string.watch_header)) {
                stringArrayResource(R.array.watch_items).forEachIndexed { i, item ->
                    if (i > 0) RowDivider()
                    BulletRow(Icons.Outlined.CheckCircle, item, tint = Sf.colors.ok)
                }
            }
            InsetGroup(header = stringResource(R.string.never_header), footer = stringResource(R.string.never_footer)) {
                stringArrayResource(R.array.never_items).forEachIndexed { i, item ->
                    if (i > 0) RowDivider()
                    BulletRow(Icons.Outlined.Close, item, tint = Sf.colors.secondary)
                }
            }
        }

        Step.ROLE -> StepScaffold(
            title = stringResource(R.string.onb_role_title),
            body = stringResource(R.string.onb_role_body),
            primary = stringResource(R.string.action_continue),
            primaryEnabled = role == DeviceRole.PARENT || childName.isNotBlank(),
            onPrimary = ::next
        ) {
            RoleOption(
                icon = Icons.Outlined.ChildCare,
                title = stringResource(R.string.role_child_title),
                body = stringResource(R.string.role_child_body),
                selected = role == DeviceRole.CHILD,
                onSelect = { role = DeviceRole.CHILD }
            )
            Spacer(Modifier.height(12.dp))
            RoleOption(
                icon = Icons.Outlined.Person,
                title = stringResource(R.string.role_parent_title),
                body = stringResource(R.string.role_parent_body),
                selected = role == DeviceRole.PARENT,
                onSelect = { role = DeviceRole.PARENT }
            )
            if (role == DeviceRole.CHILD) {
                Spacer(Modifier.height(24.dp))
                OutlinedTextField(
                    value = childName,
                    onValueChange = { childName = it.take(30) },
                    label = { Text(stringResource(R.string.onb_child_name)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words),
                    shape = Sf.buttonShape,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = Sf.colors.accent,
                        unfocusedBorderColor = Sf.colors.separator,
                        focusedContainerColor = Sf.colors.surface,
                        unfocusedContainerColor = Sf.colors.surface
                    ),
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }

        Step.USAGE -> PermissionStep(
            icon = Icons.Outlined.QueryStats,
            title = stringResource(R.string.perm_usage_title),
            why = stringResource(R.string.perm_usage_why),
            granted = permissions.usageAccess,
            onGrant = actions::openUsageAccessSettings,
            onNext = ::next
        )

        Step.LOCATION -> PermissionStep(
            icon = SfIcons.Pin,
            title = stringResource(R.string.perm_location_title),
            why = stringResource(R.string.perm_location_why),
            granted = permissions.locationAlways,
            onGrant = actions::requestLocation,
            onNext = ::next
        )

        Step.NOTIFICATIONS -> PermissionStep(
            icon = Icons.Outlined.Notifications,
            title = stringResource(R.string.perm_notifications_title),
            why = stringResource(
                if (role == DeviceRole.CHILD) R.string.perm_notifications_why_child else R.string.perm_notifications_why_parent
            ),
            granted = permissions.notifications,
            onGrant = actions::requestNotifications,
            onNext = ::next
        )

        Step.OVERLAY -> PermissionStep(
            icon = Icons.Outlined.Layers,
            title = stringResource(R.string.perm_overlay_title),
            why = stringResource(R.string.perm_overlay_why),
            granted = permissions.overlay,
            onGrant = actions::openOverlaySettings,
            onNext = ::next
        )

        Step.KEYBOARD -> PermissionStep(
            icon = Icons.Outlined.Keyboard,
            title = stringResource(R.string.perm_keyboard_title),
            why = stringResource(R.string.perm_keyboard_why),
            granted = permissions.keyboardEnabled,
            onGrant = actions::openKeyboardSettings,
            onNext = ::next
        )

        Step.PIN -> SetPinStep(
            actions = actions,
            onSaved = { code -> recoveryCode = code; next() }
        )

        Step.RECOVERY -> StepScaffold(
            title = stringResource(R.string.onb_recovery_title),
            body = stringResource(R.string.onb_recovery_body),
            primary = stringResource(R.string.onb_recovery_cta),
            onPrimary = {
                FamilyStore.update {
                    it.copy(
                        onboarded = true,
                        role = role,
                        childName = childName.trim(),
                        agreement = if (it.agreement.rules.isEmpty()) Agreement(defaultRules) else it.agreement
                    )
                }
                actions.refresh()
            }
        ) {
            Text(
                recoveryCode ?: "—",
                fontSize = 32.sp,
                letterSpacing = 4.sp,
                color = Sf.colors.ink,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .glass(Sf.groupShape)
                    .padding(vertical = 24.dp)
            )
        }
    }
}

@Composable
private fun StepScaffold(
    title: String,
    primary: String,
    onPrimary: () -> Unit,
    body: String? = null,
    primaryEnabled: Boolean = true,
    secondary: String? = null,
    onSecondary: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    Column(Modifier.fillMaxSize()) {
        Column(
            Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .statusBarsPadding()
                .padding(horizontal = Sf.gutter)
                .widthIn(max = 640.dp)
                .align(Alignment.CenterHorizontally)
        ) {
            Spacer(Modifier.height(40.dp))
            Text(
                title,
                style = MaterialTheme.typography.displaySmall.copy(fontSize = 30.sp, lineHeight = 36.sp),
                color = Sf.colors.ink,
                modifier = Modifier.semantics { heading() }
            )
            if (body != null) {
                Spacer(Modifier.height(10.dp))
                Text(body, style = MaterialTheme.typography.bodyLarge, color = Sf.colors.secondary)
            }
            Spacer(Modifier.height(28.dp))
            content()
        }
        BottomActions {
            PrimaryButton(primary, onPrimary, enabled = primaryEnabled)
            if (secondary != null && onSecondary != null) SecondaryButton(secondary, onSecondary)
        }
    }
}

@Composable
private fun InfoStep(icon: ImageVector, title: String, body: String, primary: String, onPrimary: () -> Unit) {
    StepScaffold(title = title, body = body, primary = primary, onPrimary = onPrimary) {
        Icon(icon, contentDescription = null, tint = Sf.colors.accent, modifier = Modifier.size(56.dp))
        Spacer(Modifier.height(20.dp))
        stringArrayResource(R.array.welcome_points).forEach { point ->
            Row(Modifier.padding(vertical = 8.dp), verticalAlignment = Alignment.Top) {
                Icon(Icons.Outlined.CheckCircle, null, tint = Sf.colors.accent, modifier = Modifier.size(22.dp))
                Spacer(Modifier.width(12.dp))
                Text(point, style = MaterialTheme.typography.bodyLarge, color = Sf.colors.ink)
            }
        }
    }
}

@Composable
private fun PermissionStep(
    icon: ImageVector,
    title: String,
    why: String,
    granted: Boolean,
    onGrant: () -> Unit,
    onNext: () -> Unit
) {
    StepScaffold(
        title = title,
        body = why,
        primary = stringResource(if (granted) R.string.action_continue else R.string.perm_allow),
        onPrimary = if (granted) onNext else onGrant,
        secondary = if (granted) null else stringResource(R.string.perm_later),
        onSecondary = onNext
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconTile(icon)
            Spacer(Modifier.width(12.dp))
            Text(
                stringResource(if (granted) R.string.perm_granted else R.string.perm_not_granted),
                style = MaterialTheme.typography.bodyMedium,
                color = if (granted) Sf.colors.ok else Sf.colors.secondary
            )
        }
        Spacer(Modifier.height(16.dp))
        Text(stringResource(R.string.perm_change_later), style = MaterialTheme.typography.bodySmall, color = Sf.colors.secondary)
    }
}

@Composable
private fun SetPinStep(actions: AppActions, onSaved: (String) -> Unit) {
    var first by rememberSaveable { mutableStateOf<String?>(null) }
    var entered by rememberSaveable { mutableStateOf("") }
    var mismatch by rememberSaveable { mutableStateOf(false) }
    var saving by rememberSaveable { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(entered) {
        if (entered.length < PIN_LENGTH) return@LaunchedEffect
        val firstPin = first
        if (firstPin == null) {
            first = entered; entered = ""; mismatch = false
        } else if (firstPin == entered) {
            saving = true
            scope.launch {
                val code = actions.setPin(entered)
                saving = false
                if (code != null) onSaved(code) else { first = null; entered = "" }
            }
        } else {
            first = null; entered = ""; mismatch = true
        }
    }

    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        Spacer(Modifier.height(40.dp))
        Text(
            stringResource(R.string.onb_pin_title),
            style = MaterialTheme.typography.displaySmall.copy(fontSize = 30.sp, lineHeight = 36.sp),
            color = Sf.colors.ink,
            modifier = Modifier.padding(horizontal = Sf.gutter).semantics { heading() }
        )
        Spacer(Modifier.height(10.dp))
        Text(
            stringResource(R.string.onb_pin_body),
            style = MaterialTheme.typography.bodyLarge,
            color = Sf.colors.secondary,
            modifier = Modifier.padding(horizontal = Sf.gutter)
        )
        Spacer(Modifier.weight(1f))
        PinPad(
            title = stringResource(if (first == null) R.string.pin_new else R.string.pin_confirm),
            entered = entered,
            onChange = { entered = it },
            message = if (mismatch) stringResource(R.string.pin_mismatch) else null,
            messageIsError = mismatch,
            enabled = !saving
        )
        Spacer(Modifier.height(32.dp))
    }
}

@Composable
private fun BulletRow(icon: ImageVector, text: String, tint: androidx.compose.ui.graphics.Color) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .padding(horizontal = Sf.rowPadding, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(22.dp))
        Spacer(Modifier.width(14.dp))
        Text(text, style = MaterialTheme.typography.bodyLarge, color = Sf.colors.ink)
    }
}

@Composable
private fun RoleOption(icon: ImageVector, title: String, body: String, selected: Boolean, onSelect: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .glass(Sf.groupShape)
            .border(if (selected) 2.dp else 1.dp, if (selected) Sf.colors.accent else Sf.colors.separator, Sf.groupShape)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onSelect)
            .padding(Sf.rowPadding),
        verticalAlignment = Alignment.CenterVertically
    ) {
        IconTile(icon)
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, color = Sf.colors.ink)
            Text(body, style = MaterialTheme.typography.bodySmall, color = Sf.colors.secondary)
        }
        if (selected) Icon(Icons.Outlined.CheckCircle, contentDescription = null, tint = Sf.colors.accent)
    }
}
