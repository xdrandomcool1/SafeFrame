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
import com.childsafety.engine.ui.components.EaseOutExpo
import com.childsafety.engine.ui.components.rememberReduceMotion
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.material.icons.outlined.AssignmentTurnedIn
import androidx.compose.material.icons.outlined.LightMode
import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.dp
import com.childsafety.engine.ui.components.TabBar
import com.childsafety.engine.ui.components.TabItem
import com.childsafety.engine.ui.theme.ScreenBackground
import com.childsafety.engine.ui.theme.edgeFade
import com.childsafety.engine.ui.theme.SfIcons
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.HourglassEmpty
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.atomic.AtomicLong
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.childsafety.engine.R
import com.childsafety.engine.family.DeviceRole
import com.childsafety.engine.family.FamilyState
import com.childsafety.engine.family.FamilyStore
import com.childsafety.engine.ui.child.ChildTodayScreen
import com.childsafety.engine.ui.child.TransparencyScreen
import com.childsafety.engine.ui.onboarding.OnboardingFlow
import com.childsafety.engine.ui.parent.ChildAdminScreen
import com.childsafety.engine.sync.FamilySync
import com.childsafety.engine.ui.pairing.ChildPairingScreen
import com.childsafety.engine.ui.pairing.ParentPairingScreen
import com.childsafety.engine.ui.pairing.PendingInvite
import com.childsafety.engine.ui.parent.LimitsScreen
import com.childsafety.engine.ui.parent.LocationScreen
import com.childsafety.engine.ui.parent.ParentUnlockScreen
import com.childsafety.engine.ui.parent.SettingsScreen
import com.childsafety.engine.ui.parent.TodayScreen

private enum class Tab(val label: Int) {
    TODAY(R.string.tab_today), LIMITS(R.string.tab_limits),
    SETTINGS(R.string.tab_settings), TRANSPARENCY(R.string.tab_transparency), LOCATION(R.string.tab_location);

    /** Figma toolbar glyphs: sun, hourglass, gear, eye, pin. */
    val icon: ImageVector
        @Composable get() = when (this) {
            TODAY -> SfIcons.Sun
            LIMITS -> SfIcons.Hourglass
            SETTINGS -> SfIcons.Gear
            TRANSPARENCY -> SfIcons.Eye
            LOCATION -> SfIcons.Pin
        }
}

private val ParentTabs = listOf(Tab.TODAY, Tab.LOCATION, Tab.LIMITS, Tab.SETTINGS)
private val ChildTabs = listOf(Tab.TODAY, Tab.TRANSPARENCY)

/**
 * 3.7.2: Deep-link target set by notifications (SOS map) and home-screen widgets (alerts/requests).
 * 3.7.6: launcher shortcuts add the child's time sheet and SOS confirmation, the digest the day summary.
 * 4.0: SOS 2.0 incident notifications open the incident detail (SOS_INCIDENT + incident id).
 */
enum class AppDestination { TODAY, LOCATION, SIGNALS, CHILD_TIME_REQUEST, CHILD_SOS, DAY_SUMMARY, SOS_INCIDENT, SOS_INCIDENT_LIST }

object PendingNavigation {
    data class Target(val destination: AppDestination, val signalAtMillis: Long? = null, val seq: Long, val incidentId: String? = null)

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
        state.role == DeviceRole.PARENT -> TabbedApp(
            tabs = ParentTabs,
            state = state,
            actions = actions,
            onLeaveParentMode = null,
            onOpenParentMode = {}
        )
        // 2.17.0: the child's phone no longer has the parent tabs. The rules are set on the parent's
        // phone; behind the PIN only what is bound to this phone stays (ChildAdminScreen).
        parentUnlocked -> ScreenBackground {
            BackHandler { parentUnlocked = false }
            ChildAdminScreen(state, actions, onLeave = { parentUnlocked = false })
        }
        else -> TabbedApp(
            tabs = ChildTabs,
            state = state,
            actions = actions,
            onLeaveParentMode = null,
            onOpenParentMode = { unlocking = true }
        )
    }
}

@Composable
private fun TabbedApp(
    tabs: List<Tab>,
    state: FamilyState,
    actions: AppActions,
    onLeaveParentMode: (() -> Unit)?,
    onOpenParentMode: () -> Unit
) {
    var selected by rememberSaveable(tabs) { mutableStateOf(tabs.first()) }
    if (selected !in tabs) selected = tabs.first()
    val isParent = tabs === ParentTabs
    var addingChild by rememberSaveable { mutableStateOf(false) }

    val navTarget by PendingNavigation.pending.collectAsStateWithLifecycle()
    LaunchedEffect(navTarget, isParent) {
        val target = navTarget ?: return@LaunchedEffect
        when (target.destination) {
            AppDestination.LOCATION -> {
                if (Tab.LOCATION in tabs) selected = Tab.LOCATION
                PendingNavigation.clear()
            }
            AppDestination.TODAY -> {
                selected = Tab.TODAY
                PendingNavigation.clear()
            }
            AppDestination.SIGNALS, AppDestination.DAY_SUMMARY -> {
                if (isParent) {
                    selected = Tab.TODAY // TodayScreen consumes SIGNALS / DAY_SUMMARY and opens the page
                } else {
                    PendingNavigation.clear()
                }
            }
            // 3.7.6: the child's shortcuts; ChildTodayScreen opens the sheet / the SOS confirmation.
            AppDestination.CHILD_TIME_REQUEST, AppDestination.CHILD_SOS -> {
                if (!isParent) selected = Tab.TODAY else PendingNavigation.clear()
            }
            // 4.0: SOS 2.0 incident deep links open the Today tab, which routes to the incident
            // list / detail (TodayScreen consumes SOS_INCIDENT / SOS_INCIDENT_LIST).
            AppDestination.SOS_INCIDENT, AppDestination.SOS_INCIDENT_LIST -> {
                if (isParent) selected = Tab.TODAY else PendingNavigation.clear()
            }
        }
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
                            Tab.TODAY -> if (isParent) TodayScreen(state, actions, onAddChild = openAddChild) else ChildTodayScreen(state, actions, onOpenParentMode)
                            Tab.LIMITS -> LimitsScreen(state, actions, onAddChild = openAddChild)
                            Tab.SETTINGS -> SettingsScreen(state, actions, onLeaveParentMode, onAddChild = openAddChild)
                            Tab.TRANSPARENCY -> TransparencyScreen(state)
                            Tab.LOCATION -> LocationScreen(state, onAddChild = openAddChild, onChildSelected = actions::refresh)
                        }
                    }
                }
            }
            // 2.7.0: a dot on "Ma" while there are signals the parent has not seen.
            val unread = isParent && selected != Tab.TODAY && state.signals.any { it.atMillis > state.signalsSeenAt }
            val unreadLabel = stringResource(R.string.signals_unread_a11y)
            TabBar(
                items = tabs.map { TabItem(stringResource(it.label), it.icon, badge = unread && it == Tab.TODAY, badgeDescription = unreadLabel) },
                selected = tabs.indexOf(selected),
                onSelect = { selected = tabs[it] }
            )
        }
    }
}
