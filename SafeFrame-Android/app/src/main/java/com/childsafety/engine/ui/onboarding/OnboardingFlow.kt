package com.childsafety.engine.ui.onboarding

import android.os.Build
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowLeft
import androidx.compose.material.icons.outlined.BatteryChargingFull
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Keyboard
import androidx.compose.material.icons.outlined.Layers
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Notifications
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
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.childsafety.engine.R
import com.childsafety.engine.family.Agreement
import com.childsafety.engine.family.DeviceRole
import com.childsafety.engine.family.FamilyStore
import com.childsafety.engine.ui.AppActions
import com.childsafety.engine.ui.Permissions
import com.childsafety.engine.ui.components.BottomActions
import com.childsafety.engine.ui.components.IconTile
import com.childsafety.engine.ui.components.InsetGroup
import com.childsafety.engine.ui.components.PIN_LENGTH
import com.childsafety.engine.ui.components.PinPad
import com.childsafety.engine.ui.components.PrimaryButton
import com.childsafety.engine.ui.components.RowDivider
import com.childsafety.engine.ui.rememberHaptics
import com.childsafety.engine.ui.theme.Sf
import com.childsafety.engine.ui.theme.SfBrush
import com.childsafety.engine.ui.theme.SfIcons
import com.childsafety.engine.ui.theme.SfPalette
import com.childsafety.engine.ui.theme.glass
import kotlinx.coroutines.launch

/**
 * First-run setup: welcome → role → name (child) → promise → permissions (one checklist) → PIN →
 * recovery code → ready. A progress bar and a back button sit on top of every step; the app icon
 * switches to the chosen role's icon at the end, and the pairing screen follows.
 */
private enum class Step { WELCOME, ROLE, NAME, PROMISE, PERMISSIONS, PIN, RECOVERY, READY, RESTORE }

@Composable
fun OnboardingFlow(actions: AppActions) {
    var step by rememberSaveable { mutableStateOf(Step.WELCOME) }
    var role by rememberSaveable { mutableStateOf<DeviceRole?>(null) }
    var childName by rememberSaveable { mutableStateOf("") }
    var recoveryCode by rememberSaveable { mutableStateOf<String?>(null) }
    val permissions by actions.permissions.collectAsStateWithLifecycle()
    val defaultRules = stringArrayResource(R.array.default_agreement_rules).toList()
    val haptics = rememberHaptics()

    val steps = buildList {
        add(Step.WELCOME); add(Step.ROLE)
        add(Step.NAME) // the parent names the child too; the name goes to the child's phone
        add(Step.PROMISE); add(Step.PERMISSIONS); add(Step.PIN); add(Step.RECOVERY); add(Step.READY)
    }
    var forward by remember { mutableStateOf(true) }
    fun go(to: Step) { forward = steps.indexOf(to) >= steps.indexOf(step); step = to }
    fun next() = go(steps.getOrElse(steps.indexOf(step) + 1) { Step.READY })
    fun back() { steps.getOrNull(steps.indexOf(step) - 1)?.let(::go) }
    // The PIN is saved once set: after it there is no way back, only forward.
    val canGoBack = step != Step.WELCOME && step != Step.RECOVERY && step != Step.READY && step != Step.RESTORE
    BackHandler(enabled = canGoBack) { back() }
    BackHandler(enabled = step == Step.RESTORE) { go(Step.ROLE) }

    val reduceMotion = rememberReduceMotion()
    Column(Modifier.fillMaxSize()) {
        if (step != Step.WELCOME && step != Step.RESTORE) {
            TopProgress(
                index = steps.indexOf(step), // WELCOME is step 0, so the bar starts at 1
                count = steps.size - 1,
                onBack = if (canGoBack) ::back else null
            )
        }
        AnimatedContent(
            targetState = step,
            transitionSpec = {
                if (reduceMotion) fadeIn(tween(150)) togetherWith fadeOut(tween(150))
                else {
                    val dir = if (forward) 1 else -1
                    (slideInHorizontally(tween(320)) { it / 4 * dir } + fadeIn(tween(320))) togetherWith
                        (slideOutHorizontally(tween(240)) { -it / 4 * dir } + fadeOut(tween(200)))
                }
            },
            label = "onboarding",
            modifier = Modifier.weight(1f)
        ) { current ->
            when (current) {
                Step.WELCOME -> WelcomeStep(reduceMotion, onStart = ::next)
                Step.ROLE -> RoleStep(role, onSelect = { haptics.tick(); role = it }, onNext = ::next, onRestore = { forward = true; step = Step.RESTORE })
                Step.RESTORE -> androidx.compose.foundation.layout.Box(Modifier.statusBarsPadding()) {
                    com.childsafety.engine.ui.parent.RestoreScreen(
                        onRestored = {
                            // The relay re-admitted this phone and the family key is stored: done.
                            FamilyStore.update {
                                it.copy(
                                    onboarded = true,
                                    role = DeviceRole.PARENT,
                                    agreement = if (it.agreement.rules.isEmpty()) Agreement(defaultRules) else it.agreement
                                )
                            }
                            actions.refresh()
                        },
                        onCancel = { go(Step.ROLE) }
                    )
                }
                Step.NAME -> NameStep(childName, onChange = { childName = it.take(30) }, onNext = ::next)
                Step.PROMISE -> PromiseStep(onNext = ::next)
                Step.PERMISSIONS -> PermissionsStep(role ?: DeviceRole.CHILD, permissions, actions, onNext = ::next)
                Step.PIN -> SetPinStep(role ?: DeviceRole.CHILD, actions, onSaved = { code -> recoveryCode = code; haptics.confirm(); next() })
                Step.RECOVERY -> RecoveryStep(recoveryCode, onNext = ::next)
                Step.READY -> ReadyStep(
                    role ?: DeviceRole.CHILD, childName.trim(), permissions, reduceMotion,
                    onFinish = {
                        FamilyStore.update {
                            it.copy(
                                onboarded = true,
                                role = role ?: DeviceRole.CHILD,
                                childName = childName.trim(),
                                agreement = if (it.agreement.rules.isEmpty()) Agreement(defaultRules) else it.agreement
                            )
                        }
                        actions.refresh()
                    }
                )
            }
        }
    }
}

// --- frame ---

@Composable
private fun TopProgress(index: Int, count: Int, onBack: (() -> Unit)?) {
    Row(
        Modifier.fillMaxWidth().statusBarsPadding().padding(start = 8.dp, end = Sf.gutter, top = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        val backLabel = stringResource(R.string.onb2_back)
        Box(
            Modifier.size(48.dp).clip(CircleShape)
                .then(if (onBack != null) Modifier.clickable(role = Role.Button, onClick = onBack) else Modifier)
                .semantics { contentDescription = backLabel }
                .alpha(if (onBack != null) 1f else 0f),
            contentAlignment = Alignment.Center
        ) {
            Icon(Icons.AutoMirrored.Outlined.KeyboardArrowLeft, null, tint = Color.White, modifier = Modifier.size(28.dp))
        }
        Spacer(Modifier.width(4.dp))
        val stepLabel = stringResource(R.string.onb2_step_of, index, count)
        Row(Modifier.weight(1f).semantics { contentDescription = stepLabel }, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            repeat(count) { i ->
                val filled by animateFloatAsState(if (i < index) 1f else 0f, tween(400), label = "seg")
                Box(Modifier.weight(1f).height(6.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.14f))) {
                    Box(Modifier.fillMaxWidth(filled).height(6.dp).clip(CircleShape).background(SfBrush.Time))
                }
            }
        }
    }
}

@Composable
private fun StepPage(
    title: String,
    body: String? = null,
    primary: String,
    onPrimary: () -> Unit,
    primaryEnabled: Boolean = true,
    footnote: String? = null,
    top: @Composable ColumnScope.() -> Unit = {},
    content: @Composable ColumnScope.() -> Unit
) {
    Column(Modifier.fillMaxSize()) {
        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp).widthIn(max = 640.dp).align(Alignment.CenterHorizontally)
        ) {
            Spacer(Modifier.height(24.dp))
            top()
            Text(
                title,
                style = MaterialTheme.typography.displaySmall.copy(fontSize = 32.sp, lineHeight = 38.sp, fontWeight = FontWeight.SemiBold),
                color = Color.White,
                modifier = Modifier.semantics { heading() }
            )
            if (body != null) {
                Spacer(Modifier.height(10.dp))
                Text(body, style = MaterialTheme.typography.bodyLarge.copy(fontSize = 17.sp, lineHeight = 24.sp), color = Sf.text75)
            }
            Spacer(Modifier.height(24.dp))
            content()
            Spacer(Modifier.height(16.dp))
        }
        BottomActions {
            PrimaryButton(primary, onPrimary, enabled = primaryEnabled)
            if (footnote != null) {
                Text(
                    footnote, style = MaterialTheme.typography.bodySmall, color = Sf.colors.secondary, textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth().padding(top = 10.dp)
                )
            }
        }
    }
}

// --- steps ---

@Composable
private fun WelcomeStep(reduceMotion: Boolean, onStart: () -> Unit) {
    Column(Modifier.fillMaxSize()) {
        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState()).statusBarsPadding()
                .padding(horizontal = 20.dp).widthIn(max = 640.dp).align(Alignment.CenterHorizontally),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Spacer(Modifier.height(36.dp))
            HeroEmblem(reduceMotion)
            Spacer(Modifier.height(28.dp))
            Text(
                stringResource(R.string.onb_welcome_title),
                style = MaterialTheme.typography.displaySmall.copy(fontSize = 34.sp, lineHeight = 40.sp, fontWeight = FontWeight.SemiBold),
                color = Color.White, textAlign = TextAlign.Center,
                modifier = Modifier.semantics { heading() }
            )
            Spacer(Modifier.height(12.dp))
            Text(
                stringResource(R.string.onb2_welcome_body),
                style = MaterialTheme.typography.bodyLarge.copy(fontSize = 17.sp, lineHeight = 24.sp),
                color = Sf.text75, textAlign = TextAlign.Center
            )
            Spacer(Modifier.height(28.dp))
            Column(Modifier.fillMaxWidth().glass(Sf.groupShape, fillAlpha = 0.10f)) {
                Point(SfIcons.Clock, SfPalette.Mint, R.string.onb2_point1, R.string.onb2_point1_sub)
                RowDivider()
                Point(SfIcons.Chat, SfPalette.Sunset, R.string.onb2_point2, R.string.onb2_point2_sub)
                RowDivider()
                Point(Icons.Outlined.Lock, SfPalette.Lilac, R.string.onb2_point3, R.string.onb2_point3_sub)
            }
        }
        BottomActions {
            PrimaryButton(stringResource(R.string.onb_welcome_cta), onStart)
            Text(
                stringResource(R.string.onb2_welcome_footer), style = MaterialTheme.typography.bodySmall,
                color = Sf.colors.secondary, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(top = 10.dp)
            )
        }
    }
}

@Composable
private fun Point(icon: ImageVector, tint: Color, title: Int, sub: Int) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
        IconTile(icon, tint = tint)
        Spacer(Modifier.width(14.dp))
        Column {
            Text(stringResource(title), style = MaterialTheme.typography.titleMedium, color = Color.White)
            Text(stringResource(sub), style = MaterialTheme.typography.bodyMedium, color = Sf.colors.secondary)
        }
    }
}

/** The welcome hero: the white SafeFrame shield in a glass disc, a slowly turning aurora ring. */
@Composable
private fun HeroEmblem(reduceMotion: Boolean) {
    val turn = if (reduceMotion) 0f else {
        val t = rememberInfiniteTransition(label = "hero")
        t.animateFloat(0f, 360f, infiniteRepeatable(tween(14_000, easing = LinearEasing), RepeatMode.Restart), label = "ring").value
    }
    val appear = remember { Animatable(if (reduceMotion) 1f else 0.85f) }
    LaunchedEffect(Unit) { appear.animateTo(1f, spring(dampingRatio = 0.55f, stiffness = 180f)) }
    Box(Modifier.size(196.dp).scale(appear.value), contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            drawCircle(
                Brush.radialGradient(listOf(SfPalette.AuroraBlue.copy(alpha = 0.55f), Color.Transparent), center = center, radius = size.minDimension / 2),
                radius = size.minDimension / 2
            )
        }
        Canvas(Modifier.size(164.dp).rotate(turn)) {
            drawCircle(
                Brush.sweepGradient(listOf(SfPalette.Mint, SfPalette.AuroraBlue, SfPalette.Violet, SfPalette.Mint)),
                style = Stroke(width = 5.dp.toPx())
            )
        }
        Box(
            Modifier.size(140.dp).clip(CircleShape).glass(CircleShape, fillAlpha = 0.16f),
            contentAlignment = Alignment.Center
        ) {
            Image(painterResource(R.drawable.ic_launcher_foreground), contentDescription = null, modifier = Modifier.size(150.dp))
        }
    }
}

/** The role's launcher icon, drawn from the same vectors as the adaptive icon. */
@Composable
fun AppIconBadge(role: DeviceRole, size: Dp) {
    val colors = if (role == DeviceRole.PARENT) listOf(SfPalette.AuroraBlue, SfPalette.Violet) else listOf(SfPalette.Mint, SfPalette.AuroraBlue)
    Box(
        Modifier.size(size).clip(RoundedCornerShape(size * 0.24f)).background(Brush.linearGradient(colors)),
        contentAlignment = Alignment.Center
    ) {
        Canvas(Modifier.fillMaxSize()) {
            drawRect(Brush.radialGradient(listOf(Color.White.copy(alpha = 0.30f), Color.Transparent), center = Offset(this.size.width * 0.28f, this.size.height * 0.18f), radius = this.size.width * 0.8f))
        }
        Image(
            painterResource(if (role == DeviceRole.PARENT) R.drawable.ic_launcher_parent_foreground else R.drawable.ic_launcher_child_foreground),
            contentDescription = null,
            modifier = Modifier.size(size * 1.25f)
        )
    }
}

@Composable
private fun RoleStep(role: DeviceRole?, onSelect: (DeviceRole) -> Unit, onNext: () -> Unit, onRestore: () -> Unit) {
    StepPage(
        title = stringResource(R.string.onb_role_title),
        body = stringResource(R.string.onb2_role_body),
        primary = stringResource(R.string.action_continue),
        primaryEnabled = role != null,
        footnote = stringResource(R.string.onb2_role_icon_hint),
        onPrimary = onNext
    ) {
        RoleCard(DeviceRole.CHILD, R.string.role_child_title, R.string.role_child_body, R.string.app_name, role == DeviceRole.CHILD) { onSelect(DeviceRole.CHILD) }
        Spacer(Modifier.height(14.dp))
        RoleCard(DeviceRole.PARENT, R.string.role_parent_title, R.string.role_parent_body, R.string.app_name_parent, role == DeviceRole.PARENT) { onSelect(DeviceRole.PARENT) }
        // New phone for a parent who backed up with Google: no setup, no pairing again.
        if (role == DeviceRole.PARENT && com.childsafety.engine.sync.ParentAccount.isConfigured) {
            Spacer(Modifier.height(14.dp))
            com.childsafety.engine.ui.components.CapsuleButton(
                stringResource(R.string.restore_entry), onClick = onRestore, modifier = Modifier.fillMaxWidth()
            )
        }
    }
}

@Composable
private fun RoleCard(role: DeviceRole, title: Int, body: Int, appName: Int, selected: Boolean, onSelect: () -> Unit) {
    val scale by animateFloatAsState(if (selected) 1f else 0.97f, spring(dampingRatio = 0.6f), label = "role")
    Row(
        Modifier.fillMaxWidth().graphicsLayer { scaleX = scale; scaleY = scale }
            .glass(Sf.groupShape, fillAlpha = if (selected) 0.18f else 0.08f)
            .then(if (selected) Modifier.border(2.dp, SfBrush.Primary, Sf.groupShape) else Modifier)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onSelect)
            .padding(18.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            AppIconBadge(role, 64.dp)
            Spacer(Modifier.height(6.dp))
            Text(stringResource(appName), style = MaterialTheme.typography.labelSmall, color = Sf.colors.secondary, maxLines = 1)
        }
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(stringResource(title), style = MaterialTheme.typography.titleLarge.copy(fontSize = 19.sp), color = Color.White)
            Text(stringResource(body), style = MaterialTheme.typography.bodyMedium, color = Sf.text75)
        }
        Spacer(Modifier.width(8.dp))
        Box(
            Modifier.size(26.dp).clip(CircleShape)
                .then(if (selected) Modifier.background(SfBrush.Primary) else Modifier.border(2.dp, Color.White.copy(alpha = 0.35f), CircleShape)),
            contentAlignment = Alignment.Center
        ) {
            if (selected) Icon(Icons.Outlined.Check, null, tint = Color.White, modifier = Modifier.size(16.dp))
        }
    }
}

@Composable
private fun NameStep(name: String, onChange: (String) -> Unit, onNext: () -> Unit) {
    StepPage(
        title = stringResource(R.string.onb2_name_title),
        body = stringResource(R.string.onb2_name_body),
        primary = stringResource(R.string.action_continue),
        primaryEnabled = name.isNotBlank(),
        onPrimary = onNext
    ) {
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            Box(
                Modifier.size(104.dp).clip(CircleShape).background(SfBrush.Avatar),
                contentAlignment = Alignment.Center
            ) {
                Text(name.trim().take(1).uppercase().ifEmpty { "?" }, fontSize = 44.sp, fontWeight = FontWeight.SemiBold, color = Color.White)
            }
        }
        Spacer(Modifier.height(24.dp))
        OutlinedTextField(
            value = name,
            onValueChange = onChange,
            placeholder = { Text(stringResource(R.string.onb2_name_hint), color = Sf.colors.secondary) },
            singleLine = true,
            textStyle = MaterialTheme.typography.titleLarge.copy(color = Color.White, textAlign = TextAlign.Center),
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { if (name.isNotBlank()) onNext() }),
            shape = Sf.buttonShape,
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = SfPalette.AuroraBlue,
                unfocusedBorderColor = Color.White.copy(alpha = 0.25f),
                focusedContainerColor = Color.White.copy(alpha = 0.10f),
                unfocusedContainerColor = Color.White.copy(alpha = 0.08f),
                cursorColor = Color.White
            ),
            modifier = Modifier.fillMaxWidth()
        )
    }
}

@Composable
private fun PromiseStep(onNext: () -> Unit) {
    StepPage(
        title = stringResource(R.string.onb_promise_title),
        body = stringResource(R.string.onb2_promise_body),
        primary = stringResource(R.string.onb_promise_cta),
        onPrimary = onNext
    ) {
        InsetGroup(header = stringResource(R.string.watch_header)) {
            stringArrayResource(R.array.watch_items).forEachIndexed { i, item ->
                if (i > 0) RowDivider()
                BulletRow(Icons.Outlined.CheckCircle, item, tint = SfPalette.Mint)
            }
        }
        InsetGroup(header = stringResource(R.string.never_header), footer = stringResource(R.string.never_footer)) {
            stringArrayResource(R.array.never_items).forEachIndexed { i, item ->
                if (i > 0) RowDivider()
                BulletRow(Icons.Outlined.Close, item, tint = SfPalette.Rose)
            }
        }
    }
}

private data class Perm(val icon: ImageVector?, val custom: Boolean, val tint: Color, val title: Int, val why: Int, val granted: Boolean, val grant: () -> Unit)

@Composable
private fun PermissionsStep(role: DeviceRole, p: Permissions, actions: AppActions, onNext: () -> Unit) {
    val haptics = rememberHaptics()
    val items = buildList {
        if (role == DeviceRole.CHILD) {
            add(Perm(Icons.Outlined.QueryStats, false, SfPalette.Mint, R.string.perm_usage_title, R.string.onb2_why_usage, p.usageAccess, actions::openUsageAccessSettings))
            add(Perm(null, true, SfPalette.AuroraBlue, R.string.perm_location_title, R.string.onb2_why_location, p.locationAlways, actions::requestLocation))
        }
        if (Build.VERSION.SDK_INT >= 33) {
            add(Perm(Icons.Outlined.Notifications, false, SfPalette.Sunset, R.string.perm_notifications_title,
                if (role == DeviceRole.CHILD) R.string.perm_notifications_why_child else R.string.perm_notifications_why_parent, p.notifications, actions::requestNotifications))
        }
        if (role == DeviceRole.CHILD) {
            add(Perm(Icons.Outlined.Layers, false, SfPalette.Violet, R.string.perm_overlay_title, R.string.onb2_why_overlay, p.overlay, actions::openOverlaySettings))
            add(Perm(Icons.Outlined.Keyboard, false, SfPalette.Lilac, R.string.perm_keyboard_title, R.string.onb2_why_keyboard, p.keyboardEnabled, actions::openKeyboardSettings))
            add(Perm(Icons.Outlined.BatteryChargingFull, false, SfPalette.Mint, R.string.onb2_battery_title, R.string.onb2_why_battery, p.batteryUnrestricted, actions::requestBatteryExemption))
            add(Perm(Icons.Outlined.Shield, false, SfPalette.Rose, R.string.protect_title, R.string.onb2_why_protect, p.uninstallProtection, actions::requestUninstallProtection))
        }
    }
    val done = items.count { it.granted }
    // Coming back from a system screen with the switch on: feel it.
    var lastDone by rememberSaveable { mutableIntStateOf(done) }
    LaunchedEffect(done) { if (done > lastDone) haptics.confirm(); lastDone = done }

    StepPage(
        title = stringResource(R.string.onb2_perms_title),
        body = stringResource(if (role == DeviceRole.CHILD) R.string.onb2_perms_body_child else R.string.onb2_perms_body_parent),
        primary = stringResource(R.string.action_continue),
        footnote = if (done < items.size) stringResource(R.string.onb2_perms_skip_hint) else null,
        onPrimary = onNext
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.onb2_perms_done, done, items.size), style = MaterialTheme.typography.titleSmall, color = SfPalette.Mint)
            Spacer(Modifier.width(12.dp))
            Box(Modifier.weight(1f).height(6.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.14f))) {
                val f by animateFloatAsState(if (items.isEmpty()) 1f else done / items.size.toFloat(), tween(400), label = "perm")
                Box(Modifier.fillMaxWidth(f).height(6.dp).clip(CircleShape).background(SfBrush.Time))
            }
        }
        Spacer(Modifier.height(14.dp))
        Column(Modifier.fillMaxWidth().glass(Sf.groupShape, fillAlpha = 0.10f)) {
            items.forEachIndexed { i, item ->
                if (i > 0) RowDivider()
                PermissionRow(item)
            }
        }
        Spacer(Modifier.height(10.dp))
        Text(stringResource(R.string.perm_change_later), style = MaterialTheme.typography.bodySmall, color = Sf.colors.secondary)
    }
}

@Composable
private fun PermissionRow(item: Perm) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 72.dp)
            .then(if (!item.granted) Modifier.clickable(role = Role.Button, onClick = item.grant) else Modifier)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        IconTile(if (item.custom) SfIcons.Pin else item.icon!!, tint = item.tint)
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(stringResource(item.title), style = MaterialTheme.typography.titleMedium.copy(fontSize = 16.sp), color = Color.White)
            Text(stringResource(item.why), style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp, lineHeight = 17.sp), color = Sf.colors.secondary)
        }
        Spacer(Modifier.width(10.dp))
        if (item.granted) {
            Row(
                Modifier.clip(CircleShape).background(SfPalette.Mint.copy(alpha = 0.18f)).padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Icons.Outlined.Check, null, tint = SfPalette.Mint, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text(stringResource(R.string.onb2_perm_ok), style = MaterialTheme.typography.labelMedium.copy(fontSize = 13.sp, fontWeight = FontWeight.SemiBold), color = SfPalette.Mint)
            }
        } else {
            Box(Modifier.clip(CircleShape).background(SfBrush.Primary).padding(horizontal = 12.dp, vertical = 7.dp)) {
                Text(stringResource(R.string.onb2_perm_go), style = MaterialTheme.typography.labelMedium.copy(fontSize = 13.sp, fontWeight = FontWeight.SemiBold), color = Color.White)
            }
        }
    }
}

@Composable
private fun SetPinStep(role: DeviceRole, actions: AppActions, onSaved: (String) -> Unit) {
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

    Column(Modifier.fillMaxSize().padding(horizontal = 20.dp)) {
        Spacer(Modifier.height(24.dp))
        Text(
            stringResource(R.string.onb_pin_title),
            style = MaterialTheme.typography.displaySmall.copy(fontSize = 32.sp, lineHeight = 38.sp, fontWeight = FontWeight.SemiBold),
            color = Color.White, modifier = Modifier.semantics { heading() }
        )
        Spacer(Modifier.height(10.dp))
        Text(
            stringResource(if (role == DeviceRole.CHILD) R.string.onb2_pin_body_child else R.string.onb2_pin_body_parent),
            style = MaterialTheme.typography.bodyLarge.copy(fontSize = 17.sp, lineHeight = 24.sp), color = Sf.text75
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
private fun RecoveryStep(code: String?, onNext: () -> Unit) {
    var saved by rememberSaveable { mutableStateOf(false) }
    val haptics = rememberHaptics()
    StepPage(
        title = stringResource(R.string.onb_recovery_title),
        body = stringResource(R.string.onb_recovery_body),
        primary = stringResource(R.string.action_continue),
        primaryEnabled = saved,
        onPrimary = onNext
    ) {
        Text(
            code ?: "—",
            fontSize = 34.sp, letterSpacing = 5.sp, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.SemiBold,
            color = Color.White, textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth().glass(Sf.groupShape, fillAlpha = 0.14f).border(1.dp, SfBrush.Primary, Sf.groupShape).padding(vertical = 28.dp)
        )
        Spacer(Modifier.height(18.dp))
        Row(
            Modifier.fillMaxWidth().clip(Sf.groupShape)
                .toggleable(saved, role = Role.Checkbox) { saved = it; if (it) haptics.confirm() else haptics.tick() }
                .padding(horizontal = 6.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                Modifier.size(28.dp).clip(RoundedCornerShape(9.dp))
                    .then(if (saved) Modifier.background(SfBrush.Primary) else Modifier.border(2.dp, Color.White.copy(alpha = 0.4f), RoundedCornerShape(9.dp))),
                contentAlignment = Alignment.Center
            ) {
                if (saved) Icon(Icons.Outlined.Check, null, tint = Color.White, modifier = Modifier.size(18.dp))
            }
            Spacer(Modifier.width(12.dp))
            Text(stringResource(R.string.onb2_recovery_check), style = MaterialTheme.typography.bodyLarge, color = Color.White)
        }
    }
}

@Composable
private fun ReadyStep(role: DeviceRole, name: String, p: Permissions, reduceMotion: Boolean, onFinish: () -> Unit) {
    val haptics = rememberHaptics()
    val pop = remember { Animatable(if (reduceMotion) 1f else 0.4f) }
    LaunchedEffect(Unit) {
        haptics.success()
        pop.animateTo(1f, spring(dampingRatio = 0.5f, stiffness = 220f))
    }
    StepPage(
        title = if (role == DeviceRole.CHILD && name.isNotBlank()) stringResource(R.string.onb2_ready_title_child, name) else stringResource(R.string.onb2_ready_title),
        body = stringResource(if (role == DeviceRole.CHILD) R.string.onb2_ready_body_child else R.string.onb2_ready_body_parent),
        primary = stringResource(R.string.onb2_ready_cta),
        onPrimary = onFinish,
        top = {
            Box(Modifier.fillMaxWidth().padding(bottom = 24.dp), contentAlignment = Alignment.Center) {
                Box(Modifier.scale(pop.value)) { AppIconBadge(role, 112.dp) }
                Box(
                    Modifier.padding(start = 96.dp, top = 84.dp).size(40.dp).scale(pop.value).clip(CircleShape)
                        .background(SfPalette.Mint).border(3.dp, SfPalette.Midnight, CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(Icons.Outlined.Check, null, tint = SfPalette.Midnight, modifier = Modifier.size(24.dp))
                }
            }
        }
    ) {
        Column(Modifier.fillMaxWidth().glass(Sf.groupShape, fillAlpha = 0.10f)) {
            Summary(stringResource(R.string.onb2_sum_role), stringResource(if (role == DeviceRole.CHILD) R.string.app_name else R.string.app_name_parent))
            RowDivider(inset = false)
            if (role == DeviceRole.CHILD) {
                val granted = listOf(p.usageAccess, p.locationAlways, p.overlay, p.keyboardEnabled, p.batteryUnrestricted, p.uninstallProtection).count { it } +
                    (if (Build.VERSION.SDK_INT >= 33 && p.notifications) 1 else 0)
                val total = 6 + (if (Build.VERSION.SDK_INT >= 33) 1 else 0)
                Summary(stringResource(R.string.onb2_perms_title), stringResource(R.string.onb2_perms_done, granted, total))
                RowDivider(inset = false)
            }
            Summary(stringResource(R.string.onb_pin_title), stringResource(R.string.onb2_sum_pin_ok))
            RowDivider(inset = false)
            Summary(stringResource(R.string.pairing_row), stringResource(R.string.onb2_sum_next))
        }
    }
}

@Composable
private fun Summary(label: String, value: String) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = MaterialTheme.typography.bodyLarge, color = Sf.text75, modifier = Modifier.weight(1f))
        Text(value, style = MaterialTheme.typography.titleSmall, color = Color.White)
    }
}

@Composable
private fun BulletRow(icon: ImageVector, text: String, tint: Color) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = Sf.rowPadding, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(22.dp))
        Spacer(Modifier.width(14.dp))
        Text(text, style = MaterialTheme.typography.bodyLarge, color = Color.White)
    }
}

/** System "Remove animations": no sliding, turning or bouncing. */
@Composable
private fun rememberReduceMotion(): Boolean {
    val context = LocalContext.current
    return remember {
        runCatching { Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f }.getOrDefault(false)
    }
}
