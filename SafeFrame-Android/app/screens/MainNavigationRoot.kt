package com.childsafety.engine.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.childsafety.engine.R
import com.childsafety.engine.family.DeviceRole
import com.childsafety.engine.family.FamilyState
import com.childsafety.engine.family.FamilyStore
import com.childsafety.engine.sync.FamilySync
import com.childsafety.engine.sync.ParentAccount
import com.childsafety.engine.sync.ParentProfile
import com.childsafety.engine.ui.child.ChildTodayScreen
import com.childsafety.engine.ui.child.TransparencyScreen
import com.childsafety.engine.ui.components.EaseOutExpo
import com.childsafety.engine.ui.components.TabBar
import com.childsafety.engine.ui.components.TabItem
import com.childsafety.engine.ui.components.rememberReduceMotion
import com.childsafety.engine.ui.onboarding.OnboardingFlow
import com.childsafety.engine.ui.pairing.ChildPairingScreen
import com.childsafety.engine.ui.pairing.ParentPairingScreen
import com.childsafety.engine.ui.pairing.ParentAccessGate
import com.childsafety.engine.ui.pairing.PendingInvite
import com.childsafety.engine.ui.parent.ChildAdminScreen
import com.childsafety.engine.ui.parent.LocationScreen
import com.childsafety.engine.ui.parent.ParentUnlockScreen
import com.childsafety.engine.ui.parent.SettingsScreen
import com.childsafety.engine.ui.parent.TodayScreen
import com.childsafety.engine.ui.theme.ScreenBackground
import com.childsafety.engine.ui.theme.SfIcons
import com.childsafety.engine.ui.theme.edgeFade
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.atomic.AtomicLong

/** 4.0.0: tab label and glyph for each [NavTab] (pure tab list lives in [ParentNavMapping]). */
@Composable
private fun NavTab.labelRes(): Int = when (this) {
    NavTab.TODAY -> R.string.tab_today
    NavTab.LOCATION -> R.string.tab_location
    NavTab.SETTINGS -> R.string.tab_settings
    NavTab.TRANSPARENCY -> R.string.tab_transparency
}

/** Figma toolbar glyphs: sun, pin, gear, eye. */
@Composable
private fun NavTab.icon(): ImageVector = when (this) {
    NavTab.TODAY -> SfIcons.Sun
    NavTab.LOCATION -> SfIcons.Pin
    NavTab.SETTINGS -> SfIcons.Gear
    NavTab.TRANSPARENCY -> SfIcons.Eye
}

/**
 * 3.7.2: Deep-link target set by notifications (SOS map) and home-screen widgets (alerts/requests).
 * 3.7.6: launcher shortcuts add the child's time sheet and SOS confirmation, the digest the day summary.
 * 4.0: SOS 2.0 incident notifications open the incident detail (SOS_INCIDENT + incident id) or list.
 * 4.0.2: values unchanged; [ParentNavMapping] keeps every one of them reachable with three parent tabs.
 */
enum class AppDestination {
    TODAY, LOCATION, SIGNALS, CHILD_TIME_REQUEST, CHILD_SOS, DAY_SUMMARY,
    /** 4.0 SOS 2.0: one shared incident (detail when [PendingNavigation.Target.incidentId] is set). */
    SOS_INCIDENT,
    /** 4.0 SOS 2.0: the incident list. */
    SOS_INCIDENT_LIST
}

object PendingNavigation {
    data class Target(
        val destination: AppDestination,
        val signalAtMillis: Long? = null,
        val seq: Long,
        /** 4.0 SOS 2.0: the incident a deep link opens (null = the list). */
        val incidentId: String? = null
    )

    private val seqGen = AtomicLong(0L)
    private val _pending = MutableStateFlow<Target?>(null)
    val pending: StateFlow<Target?> = _pending.asStateFlow()

    fun open(destination: AppDestination, signalAtMillis: Long? = null, incidentId: String? = null) {
        _pending.value = Target(destination, signalAtMillis, seqGen.incrementAndGet(), incidentId)
    }

    fun clear() {
        _pending.value = null
    }
}

@Composable
fun AppRoot(actions: AppActions) {
    val state by FamilyStore.state.collectAsStateWithLifecycle()
    if (!state.onboarded) {
        ScreenBackground { OnboardingFlow(actions) }
        return
    }

    // Without a pairing there is nothing to show: the pairing screen cannot be skipped or closed.
    val paired by FamilySync.paired.collectAsStateWithLifecycle()
    if (FamilySync.isConfigured && !paired && !DemoMode.active) {
        if (state.role == DeviceRole.PARENT) ParentPairingScreen(onClose = {}, closable = false)
        else ChildPairingScreen(actions, onClose = {}, closable = false)
        return
    }

    // 4.0.6: every real parent phone completes Google + profile onboarding. New pairings were
    // handled above; an existing parent keeps the family and never has to scan the QR again.
    if (state.role == DeviceRole.PARENT && !DemoMode.active) {
        val context = LocalContext.current
        remember {
            ParentAccount.load(context)
            ParentProfile.load(context)
        }
        val account by ParentAccount.status.collectAsStateWithLifecycle()
        val profile by ParentProfile.state.collectAsStateWithLifecycle()
        if (!account.signedIn || !profile.completed) {
            ParentAccessGate(actions)
            return
        }
    }

    // On the child's phone the parent view sits behind the PIN and locks again on leaving the app.
    var parentUnlocked by rememberSaveable { mutableStateOf(false) }
    var unlocking by rememberSaveable { mutableStateOf(false) }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) parentUnlocked = false
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    when {
        unlocking -> ScreenBackground {
            BackHandler { unlocking = false }
            ParentUnlockScreen(
                actions = actions,
                onUnlocked = { parentUnlocked = true; unlocking = false },
                onCancel = { unlocking = false }
            )
        }
        state.role == DeviceRole.PARENT -> {
            TabbedApp(
                tabs = ParentNavMapping.parentTabs,
                state = state,
                actions = actions,
                onLeaveParentMode = null,
                onOpenParentMode = {}
            )
            // 4.1.0 dispatcher demo: a tapped safeframe://dispatcher link asks for confirmation.
            com.childsafety.engine.ui.parent.DispatcherInviteHost(state)
        }
        // 2.17.0: the child's phone no longer has the parent tabs. The rules are set on the parent's
        // phone; behind the PIN only what is bound to this phone stays (ChildAdminScreen).
        parentUnlocked -> ScreenBackground {
            BackHandler { parentUnlocked = false }
            ChildAdminScreen(state, actions, onLeave = { parentUnlocked = false })
        }
        else -> TabbedApp(
            tabs = ParentNavMapping.childTabs,
            state = state,
            actions = actions,
            onLeaveParentMode = null,
            onOpenParentMode = { unlocking = true }
        )
    }
}

@Composable
private fun TabbedApp(
    tabs: List<NavTab>,
    state: FamilyState,
    actions: AppActions,
    onLeaveParentMode: (() -> Unit)?,
    onOpenParentMode: () -> Unit
) {
    var selected by rememberSaveable(tabs) { mutableStateOf(tabs.first()) }
    if (selected !in tabs) selected = tabs.first()
    val isParent = tabs === ParentNavMapping.parentTabs
    var addingChild by rememberSaveable { mutableStateOf(false) }

    val navTarget by PendingNavigation.pending.collectAsStateWithLifecycle()
    // 4.0.0: the pure [ParentNavMapping] decides the tab and whether the root consumes the target;
    // SIGNALS / DAY_SUMMARY stay pending for "Ma", the child's CHILD_* targets for the child's "Ma".
    LaunchedEffect(navTarget, isParent) {
        val target = navTarget ?: return@LaunchedEffect
        val resolution = ParentNavMapping.resolve(target.destination, isParent)
        val tab = resolution.tab
        if (tab != null && tab in tabs) selected = tab
        if (resolution.consumedHere) PendingNavigation.clear()
    }
    // 3.7.7 / 3.7.11: a pairing link tapped on a parent phone opens pairing directly.
    val linkedInvite by PendingInvite.flow.collectAsStateWithLifecycle()
    LaunchedEffect(linkedInvite, isParent) {
        if (linkedInvite != null && isParent) addingChild = true
    }

    if (addingChild && isParent) {
        BackHandler { addingChild = false }
        ParentPairingScreen(onClose = { addingChild = false })
        return
    }

    ScreenBackground(fadeTop = false) {
        Column(Modifier.fillMaxSize()) {
            Column(Modifier.weight(1f).edgeFade(top = true, bottom = 24.dp)) {
                // 2.16: tabs change with a short fade-through: the old page sinks back and fades,
                // the new one comes up from slightly smaller in the tab's direction (≈ 0.35 s).
                val reduce = rememberReduceMotion()
                AnimatedContent(
                    targetState = selected,
                    transitionSpec = {
                        if (reduce) {
                            fadeIn(tween(150)) togetherWith fadeOut(tween(150))
                        } else {
                            val dir = if (tabs.indexOf(targetState) > tabs.indexOf(initialState)) 1 else -1
                            (fadeIn(tween(320, delayMillis = 70, easing = EaseOutExpo)) +
                                scaleIn(tween(420, delayMillis = 70, easing = EaseOutExpo), initialScale = 0.965f) +
                                slideInHorizontally(tween(420, delayMillis = 70, easing = EaseOutExpo)) { dir * it / 14 }) togetherWith
                                (fadeOut(tween(110)) + slideOutHorizontally(tween(180)) { -dir * it / 24 })
                        }.using(SizeTransform(clip = false))
                    },
                    label = "tabs"
                ) { tab ->
                    Box(Modifier.fillMaxSize()) {
                        val openAddChild = { addingChild = true }
                        when (tab) {
                            NavTab.TODAY -> if (isParent) TodayScreen(
                                state = state,
                                actions = actions,
                                onAddChild = openAddChild,
                                // 4.0.0: the SOS attention card on "Ma" opens the map tab.
                                onOpenLocation = { selected = NavTab.LOCATION }
                            ) else ChildTodayScreen(state, actions, onOpenParentMode)
                            NavTab.SETTINGS -> SettingsScreen(state, actions, onLeaveParentMode, onAddChild = openAddChild)
                            NavTab.TRANSPARENCY -> TransparencyScreen(state)
                            NavTab.LOCATION -> LocationScreen(state, onAddChild = openAddChild, onChildSelected = actions::refresh)
                        }
                    }
                }
            }
            // 2.7.0: a dot on "Ma" while there are signals the parent has not seen.
            val unread = isParent && selected != NavTab.TODAY && state.signals.any { it.atMillis > state.signalsSeenAt }
            val unreadLabel = stringResource(R.string.signals_unread_a11y)
            TabBar(
                items = tabs.map { tab ->
                    TabItem(
                        stringResource(tab.labelRes()),
                        tab.icon(),
                        badge = unread && tab == NavTab.TODAY,
                        badgeDescription = unreadLabel
                    )
                },
                selected = tabs.indexOf(selected),
                onSelect = { selected = tabs[it] }
            )
        }
    }
}
