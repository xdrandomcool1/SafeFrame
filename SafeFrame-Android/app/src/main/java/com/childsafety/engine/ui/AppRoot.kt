package com.childsafety.engine.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Handshake
import androidx.compose.material.icons.outlined.HourglassEmpty
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.WbSunny
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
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
import com.childsafety.engine.ui.parent.AgreementScreen
import com.childsafety.engine.ui.parent.LimitsScreen
import com.childsafety.engine.ui.parent.ParentUnlockScreen
import com.childsafety.engine.ui.parent.SettingsScreen
import com.childsafety.engine.ui.parent.TodayScreen
import com.childsafety.engine.ui.theme.Sf

private enum class Tab(val label: Int, val icon: ImageVector) {
    TODAY(R.string.tab_today, Icons.Outlined.WbSunny),
    LIMITS(R.string.tab_limits, Icons.Outlined.HourglassEmpty),
    AGREEMENT(R.string.tab_agreement, Icons.Outlined.Handshake),
    SETTINGS(R.string.tab_settings, Icons.Outlined.Settings),
    TRANSPARENCY(R.string.tab_transparency, Icons.Outlined.Visibility)
}

private val ParentTabs = listOf(Tab.TODAY, Tab.LIMITS, Tab.AGREEMENT, Tab.SETTINGS)
private val ChildTabs = listOf(Tab.TODAY, Tab.AGREEMENT, Tab.TRANSPARENCY)

@Composable
fun AppRoot(actions: AppActions) {
    val state by FamilyStore.state.collectAsStateWithLifecycle()
    if (!state.onboarded) {
        OnboardingFlow(actions)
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

    val parentView = state.role == DeviceRole.PARENT || parentUnlocked
    when {
        unlocking -> {
            BackHandler { unlocking = false }
            ParentUnlockScreen(
                actions = actions,
                onUnlocked = { parentUnlocked = true; unlocking = false },
                onCancel = { unlocking = false }
            )
        }
        parentView -> TabbedApp(
            tabs = ParentTabs,
            state = state,
            actions = actions,
            onLeaveParentMode = if (state.role == DeviceRole.CHILD) ({ parentUnlocked = false }) else null,
            onOpenParentMode = {}
        )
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

    Scaffold(
        containerColor = Sf.colors.background,
        contentWindowInsets = androidx.compose.foundation.layout.WindowInsets(0),
        bottomBar = {
            // Mirrors the iOS tab bar: icon over a short label, accent for the selected tab.
            NavigationBar(containerColor = Sf.colors.surface, tonalElevation = androidx.compose.ui.unit.Dp(0f)) {
                tabs.forEach { tab ->
                    NavigationBarItem(
                        selected = selected == tab,
                        onClick = { selected = tab },
                        icon = { Icon(tab.icon, contentDescription = null) },
                        label = { Text(stringResource(tab.label), style = MaterialTheme.typography.labelMedium, maxLines = 1) },
                        colors = NavigationBarItemDefaults.colors(
                            selectedIconColor = Sf.colors.accent,
                            selectedTextColor = Sf.colors.accent,
                            indicatorColor = Sf.colors.accentSoft,
                            unselectedIconColor = Sf.colors.secondary,
                            unselectedTextColor = Sf.colors.secondary
                        )
                    )
                }
            }
        }
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            Column(Modifier.fillMaxSize()) {
                when (selected) {
                    Tab.TODAY -> if (isParent) TodayScreen(state, actions) else ChildTodayScreen(state, actions, onOpenParentMode)
                    Tab.LIMITS -> LimitsScreen(state, actions)
                    Tab.AGREEMENT -> AgreementScreen(state, asParent = isParent)
                    Tab.SETTINGS -> SettingsScreen(state, actions, onLeaveParentMode)
                    Tab.TRANSPARENCY -> TransparencyScreen(state)
                }
            }
        }
    }
}
