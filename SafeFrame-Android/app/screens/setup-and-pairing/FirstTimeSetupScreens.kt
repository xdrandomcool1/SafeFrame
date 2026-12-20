package com.childsafety.engine.ui.onboarding

import androidx.compose.ui.res.colorResource
import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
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
import com.childsafety.engine.ui.onboarding.OnboardingPlan.SetupPermission
import com.childsafety.engine.R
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
import com.childsafety.engine.ui.components.rememberReduceMotion
import com.childsafety.engine.ui.rememberHaptics
import com.childsafety.engine.ui.theme.edgeFade
import com.childsafety.engine.ui.theme.Sf
import com.childsafety.engine.ui.theme.SfIcons
import com.childsafety.engine.ui.theme.SfPalette
import com.childsafety.engine.ui.theme.surface
import com.childsafety.engine.ui.theme.paper
import com.childsafety.engine.ui.theme.LocalSf
import com.childsafety.engine.ui.theme.NightColors
import com.childsafety.engine.ui.theme.PaperColors
import com.childsafety.engine.ui.theme.SfDisplay
import com.childsafety.engine.ui.components.ArchStage
import com.childsafety.engine.ui.components.DustMode
import com.childsafety.engine.ui.components.LocalEntrance
import com.childsafety.engine.ui.components.RevealHeadline
import com.childsafety.engine.ui.components.SandDust
import com.childsafety.engine.ui.components.ShieldMark
import com.childsafety.engine.ui.components.SuccessMark
import com.childsafety.engine.ui.components.entrance
import com.childsafety.engine.ui.components.pressScale
import com.childsafety.engine.ui.components.rememberEntranceClock
import androidx.compose.runtime.CompositionLocalProvider
import kotlinx.coroutines.launch

/**
 * First-run setup: welcome → role → name (child) → promise → permissions (one checklist) → PIN →
 * recovery code (child's phone only, 2.15.0) → ready. A progress bar and a back button sit on top of every step; the app icon
 * switches to the chosen role's icon at the end, and the pairing screen follows.
 */
private enum class Step { WELCOME, ROLE, NAME, PROMISE, PERMISSIONS, PIN, RECOVERY, READY, RESTORE }

// 2.8.0 (idea 102): where a half-finished setup was left. Own prefs file and keys, so the
// FamilyState schema (owned elsewhere) is not touched.
private const val ONB_PREFS = "sf_onboarding"
private const val KEY_ONB_STEP = "sf_onboarding_step"
private const val KEY_ONB_ROLE = "sf_onboarding_role"
private const val KEY_ONB_NAME = "sf_onboarding_name"

/** The step to resume at (OnboardingPlan.resume: 2.15.0 has no PIN step on the parent's phone). */
private fun resumedStep(prefs: SharedPreferences): Step {
    val parent = prefs.getString(KEY_ONB_ROLE, null) == DeviceRole.PARENT.name
    return Step.valueOf(OnboardingPlan.resume(prefs.getString(KEY_ONB_STEP, null), parent))
}

@Composable
fun OnboardingFlow(actions: AppActions) {
    val context = LocalContext.current
    val resume = remember { context.getSharedPreferences(ONB_PREFS, Context.MODE_PRIVATE) }
    var step by rememberSaveable { mutableStateOf(resumedStep(resume)) }
    var role by rememberSaveable {
        mutableStateOf(
            resume.getString(KEY_ONB_ROLE, null)?.let { n -> DeviceRole.entries.firstOrNull { it.name == n } }
        )
    }
    var childName by rememberSaveable { mutableStateOf(resume.getString(KEY_ONB_NAME, "").orEmpty()) }
    var recoveryCode by rememberSaveable { mutableStateOf<String?>(null) }
    val permissions by actions.permissions.collectAsStateWithLifecycle()
    val haptics = rememberHaptics()

    // Written on every step change; cleared once setup is done.
    LaunchedEffect(step, role, childName) {
        resume.edit()
            .putString(KEY_ONB_STEP, step.name)
            .putString(KEY_ONB_ROLE, role?.name ?: "")
            .putString(KEY_ONB_NAME, childName)
            .apply()
    }
    fun clearResume() {
        resume.edit().remove(KEY_ONB_STEP).remove(KEY_ONB_ROLE).remove(KEY_ONB_NAME).apply()
    }

    // 2.15.0: the PIN is set on the child's phone only (OnboardingPlan).
    val steps = OnboardingPlan.steps(parent = role == DeviceRole.PARENT).map(Step::valueOf)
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
                            clearResume()
                            FamilyStore.update {
                                it.copy(
                                    onboarded = true,
                                    role = DeviceRole.PARENT
                                )
                            }
                            actions.refresh()
                            com.childsafety.engine.service.ProtectionKeepAlive.ensureAllRunning(context)
                        },
                        onCancel = { go(Step.ROLE) }
                    )
                }
                Step.NAME -> NameStep(role ?: DeviceRole.CHILD, childName, onChange = { childName = it.take(30) }, onNext = ::next)
                Step.PROMISE -> PromiseStep(onNext = ::next)
                Step.PERMISSIONS -> PermissionsStep(role ?: DeviceRole.CHILD, permissions, actions, onNext = ::next)
                Step.PIN -> SetPinStep(role ?: DeviceRole.CHILD, actions, onSaved = { code -> recoveryCode = code; haptics.confirm(); next() })
                Step.RECOVERY -> RecoveryStep(recoveryCode, onNext = ::next)
                Step.READY -> ReadyStep(
                    role ?: DeviceRole.CHILD, childName.trim(), permissions, reduceMotion,
                    onFinish = {
                        clearResume()
                        FamilyStore.update {
                            it.copy(
                                onboarded = true,
                                role = role ?: DeviceRole.CHILD,
                                childName = childName.trim()
                            )
                        }
                        actions.refresh()
                        com.childsafety.engine.service.ProtectionKeepAlive.ensureAllRunning(context)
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
            Icon(Icons.AutoMirrored.Outlined.KeyboardArrowLeft, null, tint = Sf.colors.ink, modifier = Modifier.size(24.dp))
        }
        Spacer(Modifier.width(4.dp))
        val stepLabel = stringResource(R.string.onb2_step_of, index, count)
        Row(Modifier.weight(1f).semantics { contentDescription = stepLabel }, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            repeat(count) { i ->
                val filled by animateFloatAsState(if (i < index) 1f else 0f, tween(400), label = "seg")
                Box(Modifier.weight(1f).height(4.dp).clip(CircleShape).background(SfPalette.Raised)) {
                    Box(Modifier.fillMaxWidth(filled).height(4.dp).clip(CircleShape).background(SfPalette.Primary))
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
    // 2.16: each step opens like a section of the site: the title rises in word by word, then the
    // body and the blocks one after another; the button comes last.
    val entrance = rememberEntranceClock(title)
    CompositionLocalProvider(LocalEntrance provides entrance) {
    Column(Modifier.fillMaxSize()) {
        Column(
            Modifier.weight(1f).edgeFade(top = false, bottom = 24.dp).verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp).widthIn(max = 640.dp).align(Alignment.CenterHorizontally)
        ) {
            Spacer(Modifier.height(24.dp))
            top()
            RevealHeadline(
                title,
                style = MaterialTheme.typography.displaySmall.copy(fontSize = 34.sp, lineHeight = 37.sp),
                color = Sf.colors.ink
            )
            if (body != null) {
                Spacer(Modifier.height(12.dp))
                Text(body, style = MaterialTheme.typography.bodyLarge, color = Sf.colors.secondary, modifier = Modifier.entrance(extraDelayMs = 160f))
            }
            Spacer(Modifier.height(26.dp))
            content()
            Spacer(Modifier.height(16.dp))
        }
        BottomActions(Modifier.entrance(extraDelayMs = 260f, distance = 12f)) {
            PrimaryButton(primary, onPrimary, enabled = primaryEnabled)
            if (footnote != null) {
                Text(
                    footnote, style = MaterialTheme.typography.bodySmall, color = Sf.colors.secondary, textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp)
                )
            }
        }
    }
    }
}

// --- steps ---

@Composable
private fun WelcomeStep(reduceMotion: Boolean, onStart: () -> Unit) {
    // 2.16: the site's hero. The sandstone arch rises with its warm glow, the phone comes up into it,
    // sand drifts through the light, the plate sweeps over one picture of the feed, the shield
    // settles; then the headline rises word by word. About 4 s, then everything stands still.
    val entrance = rememberEntranceClock("welcome")
    CompositionLocalProvider(LocalEntrance provides entrance) {
    Column(Modifier.fillMaxSize()) {
        Column(
            // 2.16.1: a longer fade, so the top edge of the points card no longer shows as a hard
            // sliver above the button before the page is scrolled.
            Modifier.weight(1f).edgeFade(top = false, bottom = 76.dp, bottomClear = 30.dp).verticalScroll(rememberScrollState()).statusBarsPadding()
                .padding(horizontal = 20.dp).widthIn(max = 640.dp).align(Alignment.CenterHorizontally),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Spacer(Modifier.height(14.dp))
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.entrance(distance = 8f)) {
                ShieldMark(Modifier.size(width = 15.dp, height = 17.dp), color = SfPalette.Ink)
                Spacer(Modifier.width(8.dp))
                Text("SafeFrame", style = MaterialTheme.typography.titleMedium.copy(fontFamily = SfDisplay, letterSpacing = (-0.3).sp), color = Sf.colors.ink)
            }
            androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
                val archW = (maxWidth * 0.84f).coerceAtMost(330.dp)
                Box(Modifier.size(width = maxWidth, height = archW * 1.42f), contentAlignment = Alignment.BottomCenter) {
                    ArchStage(archW, Modifier.padding(bottom = 6.dp), contentDelayMs = 700) {
                        com.childsafety.engine.ui.components.ProtectionPreview(
                            label = stringResource(R.string.preview_covered),
                            description = stringResource(R.string.preview_a11y),
                            width = archW * 0.46f,
                            startDelayMs = 1_900,
                            modifier = Modifier.padding(bottom = archW * 0.05f)
                        )
                    }
                    SandDust(Modifier.fillMaxSize(), mode = DustMode.BEAM, count = 54, durationMs = 5_200L)
                }
            }
            Spacer(Modifier.height(18.dp))
            RevealHeadline(
                stringResource(R.string.onb_welcome_title),
                style = MaterialTheme.typography.displaySmall.copy(fontSize = 40.sp, lineHeight = 42.sp),
                color = Sf.colors.ink, textAlign = TextAlign.Center,
                delayMs = 900
            )
            Spacer(Modifier.height(14.dp))
            Text(
                stringResource(R.string.onb2_welcome_body),
                style = MaterialTheme.typography.bodyLarge,
                color = Sf.colors.secondary, textAlign = TextAlign.Center,
                modifier = Modifier.entrance(extraDelayMs = 1_100f)
            )
            Spacer(Modifier.height(30.dp))
            Column(Modifier.fillMaxWidth().entrance(extraDelayMs = 1_200f).surface(Sf.groupShape).padding(vertical = 4.dp)) {
                Point(SfIcons.Clock, R.string.onb2_point1, R.string.onb2_point1_sub)
                RowDivider()
                Point(SfIcons.Chat, R.string.onb2_point2, R.string.onb2_point2_sub)
                RowDivider()
                Point(Icons.Outlined.Lock, R.string.onb2_point3, R.string.onb2_point3_sub)
            }
            // Room for the fade: scrolled to the end, the card stays fully visible.
            Spacer(Modifier.height(80.dp))
        }
        BottomActions(Modifier.entrance(extraDelayMs = 1_300f, distance = 12f)) {
            PrimaryButton(stringResource(R.string.onb_welcome_cta), onStart)
            Text(
                stringResource(R.string.onb2_welcome_footer), style = MaterialTheme.typography.bodySmall,
                color = Sf.colors.muted, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(top = 8.dp)
            )
        }
    }
    }
}

@Composable
private fun Point(icon: ImageVector, title: Int, sub: Int) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        IconTile(icon)
        Spacer(Modifier.width(16.dp))
        Column {
            Text(stringResource(title), style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium), color = Sf.colors.ink)
            Text(stringResource(sub), style = MaterialTheme.typography.bodyMedium, color = Sf.colors.secondary)
        }
    }
}

/** The role's launcher icon, drawn from the same vectors as the adaptive icon. */
@Composable
fun AppIconBadge(role: DeviceRole, size: Dp) {
    Box(
        // 2.16: a hairline keeps the forest parent icon visible on the forest cards.
        Modifier.size(size).clip(RoundedCornerShape(size * 0.24f))
            .border(1.dp, SfPalette.Line2, RoundedCornerShape(size * 0.24f))
            .background(colorResource(
            if (role == DeviceRole.PARENT) R.color.ic_launcher_parent_bg else R.color.ic_launcher_child_bg
        )),
        contentAlignment = Alignment.Center
    ) {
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
                stringResource(R.string.google_restore_entry), onClick = onRestore, modifier = Modifier.fillMaxWidth()
            )
        }
    }
}

@Composable
private fun RoleCard(role: DeviceRole, title: Int, body: Int, appName: Int, selected: Boolean, onSelect: () -> Unit) {
    // 2.16: the chosen card turns into the site's sand "light moment" and lifts a little; a press
    // sinks it. One spring, on the tap only.
    val interaction = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
    val reduce = rememberReduceMotion()
    val lift by animateFloatAsState(if (selected && !reduce) 1f else 0f, spring(dampingRatio = 0.6f, stiffness = 380f), label = "roleLift")
    CompositionLocalProvider(LocalSf provides if (selected) PaperColors else NightColors) {
    Row(
        Modifier.fillMaxWidth()
            .entrance()
            .graphicsLayer { translationY = -lift * 3.dp.toPx(); shadowElevation = lift * 10.dp.toPx(); shape = Sf.groupShape }
            .pressScale(interaction, 0.97f)
            .then(if (selected) Modifier.paper(Sf.groupShape) else Modifier.surface(Sf.groupShape))
            .selectable(selected = selected, interactionSource = interaction, indication = androidx.compose.material.ripple.rememberRipple(), role = Role.RadioButton, onClick = onSelect)
            .padding(16.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        // Fixed width: the two cards' icons and titles line up whatever the app name's length.
        Column(Modifier.width(88.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            AppIconBadge(role, 64.dp)
            Spacer(Modifier.height(8.dp))
            Text(
                stringResource(appName),
                style = MaterialTheme.typography.labelSmall,
                color = Sf.colors.muted,
                maxLines = 2,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center
            )
        }
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(stringResource(title), style = MaterialTheme.typography.titleMedium, color = Sf.colors.ink)
            Text(stringResource(body), style = MaterialTheme.typography.bodyMedium, color = Sf.colors.secondary)
        }
        Spacer(Modifier.width(8.dp))
        Box(
            Modifier.size(26.dp).clip(CircleShape)
                .then(if (selected) Modifier.background(SfPalette.TerraButton) else Modifier.border(1.5.dp, SfPalette.Ink.copy(alpha = 0.3f), CircleShape)),
            contentAlignment = Alignment.Center
        ) {
            androidx.compose.animation.AnimatedVisibility(
                selected,
                enter = androidx.compose.animation.scaleIn(spring(dampingRatio = 0.5f, stiffness = 600f), initialScale = 0.3f) + fadeIn(),
                exit = fadeOut(tween(100))
            ) {
                Icon(Icons.Outlined.Check, null, tint = SfPalette.OnButton, modifier = Modifier.size(16.dp))
            }
        }
    }
    }
}

@Composable
private fun NameStep(role: DeviceRole, name: String, onChange: (String) -> Unit, onNext: () -> Unit) {
    StepPage(
        title = stringResource(R.string.onb2_name_title),
        body = stringResource(if (role == DeviceRole.PARENT) R.string.onb2_name_body_parent else R.string.onb2_name_body),
        primary = stringResource(R.string.action_continue),
        primaryEnabled = name.isNotBlank(),
        onPrimary = onNext
    ) {
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            Box(
                Modifier.entrance().size(104.dp).clip(CircleShape)
                    .background(Brush.linearGradient(listOf(SfPalette.Sand2, SfPalette.Sand)))
                    .border(1.dp, Color.White.copy(alpha = 0.5f), CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Text(name.trim().take(1).uppercase().ifEmpty { "?" }, style = MaterialTheme.typography.displaySmall.copy(fontSize = 44.sp, lineHeight = 48.sp), color = SfPalette.PaperInk)
            }
        }
        Spacer(Modifier.height(24.dp))
        OutlinedTextField(
            modifier = Modifier.fillMaxWidth().entrance(),
            value = name,
            onValueChange = onChange,
            placeholder = { Text(stringResource(R.string.onb2_name_hint), color = Sf.colors.secondary) },
            singleLine = true,
            textStyle = MaterialTheme.typography.titleMedium.copy(fontSize = 20.sp, color = Sf.colors.ink, textAlign = TextAlign.Start),
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { if (name.isNotBlank()) onNext() }),
            shape = Sf.buttonShape,
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = SfPalette.Primary,
                unfocusedBorderColor = SfPalette.Ink.copy(alpha = 0.16f),
                focusedContainerColor = SfPalette.Raised,
                unfocusedContainerColor = SfPalette.Card,
                cursorColor = SfPalette.Primary
            )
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
}

private data class Perm(val icon: ImageVector?, val custom: Boolean, val title: Int, val why: Int, val granted: Boolean, val grant: () -> Unit)

private fun Permissions.granted(kind: SetupPermission): Boolean = when (kind) {
    SetupPermission.USAGE -> usageAccess
    SetupPermission.LOCATION -> locationAlways
    SetupPermission.NOTIFICATIONS -> notifications
    SetupPermission.OVERLAY -> overlay
    SetupPermission.KEYBOARD_ENABLED -> keyboardEnabled
    SetupPermission.KEYBOARD_SELECTED -> keyboardSelected
    SetupPermission.BATTERY -> batteryUnrestricted
    SetupPermission.UNINSTALL_PROTECTION -> uninstallProtection
}

@Composable
private fun PermissionsStep(role: DeviceRole, p: Permissions, actions: AppActions, onNext: () -> Unit) {
    val haptics = rememberHaptics()
    val items = OnboardingPlan.permissions(parent = role == DeviceRole.PARENT, sdk = Build.VERSION.SDK_INT).map { kind ->
        val on = p.granted(kind)
        when (kind) {
            SetupPermission.USAGE -> Perm(Icons.Outlined.QueryStats, false, R.string.perm_usage_title, R.string.onb2_why_usage, on, actions::openUsageAccessSettings)
            SetupPermission.LOCATION -> Perm(null, true, R.string.perm_location_title, R.string.onb2_why_location, on, actions::requestLocation)
            SetupPermission.NOTIFICATIONS -> Perm(Icons.Outlined.Notifications, false, R.string.perm_notifications_title,
                if (role == DeviceRole.CHILD) R.string.perm_notifications_why_child else R.string.perm_notifications_why_parent, on, actions::requestNotifications)
            SetupPermission.OVERLAY -> Perm(Icons.Outlined.Layers, false, R.string.perm_overlay_title, R.string.onb2_why_overlay, on, actions::openOverlaySettings)
            SetupPermission.KEYBOARD_ENABLED -> Perm(Icons.Outlined.Keyboard, false, R.string.perm_keyboard_title, R.string.onb2_why_keyboard, on, actions::openKeyboardSettings)
            SetupPermission.KEYBOARD_SELECTED -> Perm(Icons.Outlined.CheckCircle, false, R.string.perm_keyboard_default_title, R.string.onb2_why_keyboard_default, on, actions::openKeyboardPicker)
            SetupPermission.BATTERY -> Perm(Icons.Outlined.BatteryChargingFull, false, R.string.onb2_battery_title, R.string.onb2_why_battery, on, actions::requestBatteryExemption)
            SetupPermission.UNINSTALL_PROTECTION -> Perm(Icons.Outlined.Shield, false, R.string.protect_title, R.string.onb2_why_protect, on, actions::requestUninstallProtection)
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
        footnote = when {
            // The one skip that silently breaks things: say what it costs (2.6.0).
            role == DeviceRole.CHILD && !p.usageAccess -> stringResource(R.string.onb2_perms_usage_missing)
            done < items.size -> stringResource(R.string.onb2_perms_skip_hint)
            else -> null
        },
        onPrimary = onNext
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.entrance()) {
            Text(stringResource(R.string.onb2_perms_done, done, items.size), style = Sf.figure.copy(fontSize = 13.sp), color = Sf.colors.secondary)
            Spacer(Modifier.width(12.dp))
            Box(Modifier.weight(1f).height(4.dp).clip(CircleShape).background(SfPalette.Raised)) {
                val f by animateFloatAsState(if (items.isEmpty()) 1f else done / items.size.toFloat(), tween(400), label = "perm")
                Box(Modifier.fillMaxWidth(f).height(4.dp).clip(CircleShape).background(SfPalette.Primary))
            }
        }
        Spacer(Modifier.height(16.dp))
        Column(Modifier.fillMaxWidth().entrance().surface(Sf.groupShape)) {
            items.forEachIndexed { i, item ->
                if (i > 0) RowDivider()
                PermissionRow(item)
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(stringResource(R.string.perm_change_later), style = MaterialTheme.typography.bodySmall, color = Sf.colors.muted)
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
        IconTile(if (item.custom) SfIcons.Pin else item.icon!!)
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text(stringResource(item.title), style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium), color = Sf.colors.ink)
            Text(stringResource(item.why), style = MaterialTheme.typography.bodySmall, color = Sf.colors.secondary)
        }
        Spacer(Modifier.width(12.dp))
        if (item.granted) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Outlined.Check, null, tint = Sf.colors.ok, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text(stringResource(R.string.onb2_perm_ok), style = MaterialTheme.typography.bodySmall, color = Sf.colors.secondary)
            }
        } else {
            Box(Modifier.clip(Sf.chipShape).background(SfPalette.Pill).padding(horizontal = 14.dp, vertical = 8.dp)) {
                Text(stringResource(R.string.onb2_perm_go), style = MaterialTheme.typography.labelMedium.copy(fontSize = 13.sp), color = SfPalette.OnPill)
            }
        }
    }
}

@Composable
private fun SetPinStep(role: DeviceRole, actions: AppActions, onSaved: (String) -> Unit) {
    var first by rememberSaveable { mutableStateOf<String?>(null) }
    var entered by rememberSaveable { mutableStateOf("") }
    var mismatch by rememberSaveable { mutableStateOf(false) }
    var mismatches by rememberSaveable { mutableIntStateOf(0) }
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
            first = null; entered = ""; mismatch = true; mismatches++
        }
    }

    Column(Modifier.fillMaxSize().padding(horizontal = 20.dp)) {
        Spacer(Modifier.height(24.dp))
        RevealHeadline(
            stringResource(R.string.onb_pin_title),
            style = MaterialTheme.typography.displaySmall.copy(fontSize = 34.sp, lineHeight = 37.sp),
            color = Sf.colors.ink
        )
        Spacer(Modifier.height(8.dp))
        Text(
            stringResource(if (role == DeviceRole.CHILD) R.string.onb2_pin_body_child else R.string.onb2_pin_body_parent),
            style = MaterialTheme.typography.bodyLarge, color = Sf.colors.secondary
        )
        Spacer(Modifier.weight(1f))
        PinPad(
            title = stringResource(if (first == null) R.string.pin_new else R.string.pin_confirm),
            entered = entered,
            onChange = { entered = it },
            message = if (mismatch) stringResource(R.string.pin_mismatch) else null,
            messageIsError = mismatch,
            enabled = !saving,
            errorCount = mismatches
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
            style = Sf.figure.copy(fontSize = 30.sp, lineHeight = 36.sp, letterSpacing = 3.sp),
            color = SfPalette.PaperInk, textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth().entrance().paper(Sf.groupShape).padding(vertical = 30.dp)
        )
        Spacer(Modifier.height(16.dp))
        Row(
            Modifier.fillMaxWidth().entrance().clip(Sf.groupShape)
                .toggleable(saved, role = Role.Checkbox) { saved = it; if (it) haptics.confirm() else haptics.tick() }
                .padding(horizontal = 6.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                Modifier.size(24.dp).clip(RoundedCornerShape(6.dp))
                    .then(if (saved) Modifier.background(SfPalette.Primary) else Modifier.border(1.5.dp, SfPalette.Ink.copy(alpha = 0.3f), RoundedCornerShape(6.dp))),
                contentAlignment = Alignment.Center
            ) {
                if (saved) Icon(Icons.Outlined.Check, null, tint = SfPalette.OnPrimary, modifier = Modifier.size(16.dp))
            }
            Spacer(Modifier.width(12.dp))
            Text(stringResource(R.string.onb2_recovery_check), style = MaterialTheme.typography.bodyLarge, color = Sf.colors.ink)
        }
    }
}

@Composable
private fun ReadyStep(role: DeviceRole, name: String, p: Permissions, reduceMotion: Boolean, onFinish: () -> Unit) {
    val haptics = rememberHaptics()
    LaunchedEffect(Unit) { haptics.success() }
    StepPage(
        title = if (role == DeviceRole.CHILD && name.isNotBlank()) stringResource(R.string.onb2_ready_title_child, name) else stringResource(R.string.onb2_ready_title),
        body = stringResource(if (role == DeviceRole.CHILD) R.string.onb2_ready_body_child else R.string.onb2_ready_body_parent),
        primary = stringResource(R.string.onb2_ready_cta),
        onPrimary = onFinish,
        top = {
            // 2.16: the success moment: the role's icon, a ring that draws itself round it, a check
            // and a burst of sand (one shot, ~2.6 s).
            Box(Modifier.fillMaxWidth().padding(bottom = 8.dp), contentAlignment = Alignment.Center) {
                SuccessMark(150.dp)
                Box(Modifier.entrance(extraDelayMs = 200f)) { AppIconBadge(role, 92.dp) }
            }
        }
    ) {
        Column(Modifier.fillMaxWidth().entrance().surface(Sf.groupShape).padding(vertical = 4.dp)) {
            Summary(stringResource(R.string.onb2_sum_role), stringResource(if (role == DeviceRole.CHILD) R.string.app_name else R.string.app_name_parent))
            RowDivider(inset = false)
            if (role == DeviceRole.CHILD) {
                // The same list the permissions step shows (4.0.3).
                val kinds = OnboardingPlan.permissions(parent = false, sdk = Build.VERSION.SDK_INT)
                val granted = kinds.count { p.granted(it) }
                val total = kinds.size
                Summary(stringResource(R.string.onb2_perms_title), stringResource(R.string.onb2_perms_done, granted, total))
                RowDivider(inset = false)
            }
            Summary(stringResource(R.string.onb_pin_title), stringResource(if (role == DeviceRole.CHILD) R.string.onb2_sum_pin_ok else R.string.onb2_sum_pin_parent))
            RowDivider(inset = false)
            Summary(stringResource(R.string.pairing_row), stringResource(R.string.onb2_sum_next))
        }
    }
}

@Composable
private fun Summary(label: String, value: String) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = MaterialTheme.typography.bodyLarge, color = Sf.text75, modifier = Modifier.weight(1f))
        Text(value, style = MaterialTheme.typography.titleSmall, color = Sf.colors.ink)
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
        Text(text, style = MaterialTheme.typography.bodyLarge, color = Sf.colors.ink)
    }
}
