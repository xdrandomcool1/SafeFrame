package com.childsafety.engine.shots

import androidx.compose.runtime.Composable
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.activity.ComponentActivity
import androidx.test.core.app.ApplicationProvider
import com.childsafety.engine.family.DeviceRole
import com.childsafety.engine.family.FamilyStore
import com.childsafety.engine.ui.AppRoot
import com.childsafety.engine.ui.DemoMode
import com.childsafety.engine.ui.PreviewActions
import com.childsafety.engine.ui.theme.SafeFrameTheme
import com.github.takahirom.roborazzi.captureRoboImage
import com.github.takahirom.roborazzi.captureScreenRoboImage
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "hu-rHU-w412dp-h915dp-xxhdpi", application = android.app.Application::class)
class ShotTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private fun shot(name: String) { rule.waitForIdle(); rule.mainClock.advanceTimeBy(4000); rule.waitForIdle(); captureScreenRoboImage("shots/$name.png") }
    private fun start(role: DeviceRole, scenario: DemoMode.Scenario = DemoMode.Scenario.CALM) {
        FamilyStore.init(ApplicationProvider.getApplicationContext())
        DemoMode.demoRole = role; DemoMode.active = true; DemoMode.applyScenario(scenario)
        rule.setContent { SafeFrameTheme { AppRoot(PreviewActions().also { it.screenProtectionRunning.value = true }) } }
    }
    private fun tap(text: String) { rule.onAllNodes(hasText(text, substring = true) and hasClickAction()).onFirst().performScrollToSafe().performClick(); rule.waitForIdle() }
    private fun SemanticsNodeInteraction.performScrollToSafe(): SemanticsNodeInteraction { try { performScrollTo() } catch (e: Throwable) {}; return this }
    private fun tab(desc: String) { rule.onAllNodes((hasText(desc) or hasContentDescription(desc)) and hasClickAction()).onLast().performClick(); rule.waitForIdle() }
    private fun swipe() { rule.onRoot().performTouchInput { swipeUp(startY = height * 0.75f, endY = height * 0.2f) }; rule.waitForIdle() }

    @Test fun childToday() { start(DeviceRole.CHILD); shot("child-today"); swipe(); shot("child-today-2") }
    @Test fun childAsk() { start(DeviceRole.CHILD); tap("Több időt kérek"); shot("child-ask") }
    @Test fun childPending() { start(DeviceRole.CHILD, DemoMode.Scenario.REQUEST); shot("child-pending") }
    @Test fun childSee() { start(DeviceRole.CHILD); tab("Mit lát?"); shot("child-see") }
    @Test fun parentToday() { start(DeviceRole.PARENT); shot("parent-today"); swipe(); shot("parent-today-2") }
    @Test fun parentRequest() { start(DeviceRole.PARENT, DemoMode.Scenario.REQUEST); shot("parent-request"); tap("25 perc"); shot("parent-approve") }
    @Test fun parentSettings() { start(DeviceRole.PARENT); tab("Beállítások"); shot("parent-settings"); swipe(); shot("parent-settings-2") }
    @Test fun parentLimits() { start(DeviceRole.PARENT); tab("Beállítások"); tap("Korlátok"); shot("parent-limits"); swipe(); shot("parent-limits-2") }
    @Test fun parentAi() { start(DeviceRole.PARENT); tab("Beállítások"); tap("AI"); shot("parent-ai"); swipe(); shot("parent-ai-2") }
    @Test fun parentChildPhone() { start(DeviceRole.PARENT); tab("Beállítások"); tap("A gyerek telefonja"); shot("parent-childphone") }
    @Test fun parentDay() { start(DeviceRole.PARENT); tap("Mai összefoglaló"); shot("parent-day") }
}

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "hu-rHU-w412dp-h915dp-xxhdpi", application = android.app.Application::class)
class BlockShotTest {
    @get:Rule val rule = createAndroidComposeRule<com.childsafety.engine.limits.BlockActivity>()
    @Test fun block() { rule.waitForIdle(); rule.mainClock.advanceTimeBy(5000); rule.waitForIdle(); captureScreenRoboImage("shots/child-block.png") }
}
