package com.childsafety.engine.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.childsafety.engine.R
import com.childsafety.engine.ui.components.EaseOutExpo
import com.childsafety.engine.ui.components.pressScale
import com.childsafety.engine.ui.components.rememberReduceMotion
import com.childsafety.engine.ui.theme.Sf
import com.childsafety.engine.ui.theme.SfIcons
import com.childsafety.engine.ui.theme.SfPalette

/**
 * 4.0.8 demo scenario selector (debug builds, `sf_demo`): a floating button above the tab bar
 * opens a one-tap picker for the four pre-wired demo states ([DemoMode.Scenario]). Every switch
 * is an in-memory state mutation ([DemoMode.applyScenario] → [FamilyStore.updateMemoryOnly]), so
 * the UI changes at once, no network round is involved, and nothing reaches SharedPreferences —
 * an app restart returns to the real family state.
 *
 * Design: forest tokens only ([SfPalette], [Sf.colors], [Sf.shapes]); the sheet enters and leaves
 * with the shared one-shot card/slide transitions, the FAB presses on the shared spring — nothing
 * loops (AGENTS.md rule 8), and [rememberReduceMotion] collapses every move to a short fade.
 */
@Composable
fun DemoScenarioOverlay() {
    if (!DemoMode.active) return
    val scenario by DemoMode.scenario.collectAsStateWithLifecycle()
    var sheetOpen by remember { mutableStateOf(false) }
    val reduce = rememberReduceMotion()

    Box(Modifier.fillMaxSize()) {
        // --- The floating button, bottom-end above the tab bar. ---
        AnimatedVisibility(
            visible = !sheetOpen,
            enter = fadeIn(tween(200)),
            exit = fadeOut(tween(150)),
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .navigationBarsPadding()
                .padding(end = 18.dp, bottom = 84.dp)
        ) {
            DemoFab(scenario = scenario, onClick = { sheetOpen = true })
        }

        // --- The picker sheet: scrim + bottom card, one-shot transitions only. ---
        AnimatedVisibility(
            visible = sheetOpen,
            enter = fadeIn(tween(220)),
            exit = fadeOut(tween(180))
        ) {
            Box(
                Modifier
                    .fillMaxSize()
                    .background(Color(0xFF050705).copy(alpha = 0.66f))
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        role = Role.Button,
                        onClick = { sheetOpen = false }
                    )
            )
        }
        AnimatedVisibility(
            visible = sheetOpen,
            enter = if (reduce) fadeIn(tween(150))
            else slideInVertically(tween(380, easing = EaseOutExpo)) { it } + fadeIn(tween(280)),
            exit = if (reduce) fadeOut(tween(150))
            else slideOutVertically(tween(260)) { it } + fadeOut(tween(180)),
            modifier = Modifier.align(Alignment.BottomCenter)
        ) {
            DemoScenarioSheet(
                current = scenario,
                onPick = { picked ->
                    DemoMode.applyScenario(picked)
                    sheetOpen = false
                },
                onDismiss = { sheetOpen = false },
                onDeactivate = {
                    DemoMode.deactivate()
                    sheetOpen = false
                }
            )
        }
    }
}

/**
 * The floating button: a terracotta disc with a play glyph and the current scenario's number as a
 * small sand badge, so the exhibitor can see the active state without opening the sheet.
 */
@Composable
private fun DemoFab(scenario: DemoMode.Scenario, onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val scenarioLabel = stringResource(scenario.labelRes())
    val label = stringResource(R.string.demo_fab_a11y, scenarioLabel)
    val index = scenario.ordinal + 1
    Box(
        Modifier
            .semantics { contentDescription = label }
            .shadow(10.dp, CircleShape, clip = false, ambientColor = SfPalette.Terra, spotColor = SfPalette.Terra)
            .size(56.dp)
            .clip(CircleShape)
            .background(SfPalette.TerraButton)
            .pressScale(interaction, 0.92f)
            .clickable(interaction, androidx.compose.material.ripple.rememberRipple(color = Color.White), role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            Icons.Outlined.PlayArrow,
            contentDescription = null,
            tint = SfPalette.OnButton,
            modifier = Modifier.size(26.dp)
        )
        // Scenario index badge, top-end: a small sand disc with the number.
        Box(
            Modifier
                .align(Alignment.TopEnd)
                .padding(top = 2.dp, end = 2.dp)
                .size(20.dp)
                .clip(CircleShape)
                .background(SfPalette.Sand3),
            contentAlignment = Alignment.Center
        ) {
            Text(
                "$index",
                style = MaterialTheme.typography.labelSmall,
                color = SfPalette.PaperInk
            )
        }
    }
}

/** The bottom sheet: the four scenarios as rows, the active one checked, plus "demo off". */
@Composable
private fun DemoScenarioSheet(
    current: DemoMode.Scenario,
    onPick: (DemoMode.Scenario) -> Unit,
    onDismiss: () -> Unit,
    onDeactivate: () -> Unit
) {
    Column(
        Modifier
            .fillMaxWidth()
            .clip(Sf.sheetShape)
            .background(SfPalette.Sheet)
            .padding(horizontal = Sf.gutter)
            .padding(top = 18.dp)
            .navigationBarsPadding()
            .padding(bottom = 18.dp)
    ) {
        // Sheet handle.
        Box(
            Modifier
                .align(Alignment.CenterHorizontally)
                .size(width = 40.dp, height = 4.dp)
                .clip(CircleShape)
                .background(SfPalette.Line2)
        )
        Spacer(Modifier.height(16.dp))
        Text(
            stringResource(R.string.demo_sheet_title),
            style = MaterialTheme.typography.titleLarge,
            color = Sf.colors.ink
        )
        Spacer(Modifier.height(4.dp))
        Text(
            stringResource(R.string.demo_sheet_subtitle),
            style = MaterialTheme.typography.bodySmall,
            color = Sf.colors.muted
        )
        Spacer(Modifier.height(14.dp))

        DemoMode.Scenario.entries.forEachIndexed { index, item ->
            if (index > 0) Spacer(Modifier.height(8.dp))
            DemoScenarioRow(
                scenario = item,
                selected = item == current,
                onClick = { onPick(item) }
            )
        }

        Spacer(Modifier.height(14.dp))
        // "Demo off": leaves demo mode entirely; the overlay never comes back this run.
        Row(
            Modifier
                .fillMaxWidth()
                .clip(Sf.buttonShape)
                .background(SfPalette.Raised)
                .clickable(role = Role.Button, onClick = onDeactivate)
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center
        ) {
            Text(
                stringResource(R.string.demo_turn_off),
                style = MaterialTheme.typography.labelLarge,
                color = Sf.colors.secondary
            )
        }
        Spacer(Modifier.height(6.dp))
        Row(
            Modifier
                .fillMaxWidth()
                .clip(Sf.buttonShape)
                .clickable(role = Role.Button, onClick = onDismiss)
                .padding(vertical = 10.dp),
            horizontalArrangement = Arrangement.Center
        ) {
            Text(
                stringResource(R.string.action_cancel),
                style = MaterialTheme.typography.labelMedium,
                color = Sf.colors.muted
            )
        }
    }
}

/** One scenario row: icon well, Hungarian label, one-line description, check when active. */
@Composable
private fun DemoScenarioRow(
    scenario: DemoMode.Scenario,
    selected: Boolean,
    onClick: () -> Unit
) {
    val interaction = remember { MutableInteractionSource() }
    Row(
        Modifier
            .fillMaxWidth()
            .clip(Sf.tileShape)
            .background(if (selected) SfPalette.Terra.copy(alpha = 0.10f) else SfPalette.Raised)
            .border(1.dp, if (selected) SfPalette.Terra.copy(alpha = 0.45f) else SfPalette.Hairline, Sf.tileShape)
            .pressScale(interaction, 0.98f)
            .clickable(interaction, androidx.compose.material.ripple.rememberRipple(), role = Role.Button, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            Modifier
                .size(40.dp)
                .clip(Sf.iconTileShape)
                .background(if (selected) SfPalette.Terra.copy(alpha = 0.18f) else SfPalette.Raised),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                scenario.icon(),
                contentDescription = null,
                tint = if (selected) SfPalette.Terra else Sf.colors.secondary,
                modifier = Modifier.size(20.dp)
            )
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(
                stringResource(scenario.labelRes()),
                style = MaterialTheme.typography.titleSmall,
                color = Sf.colors.ink
            )
            Spacer(Modifier.height(2.dp))
            Text(
                stringResource(scenario.descriptionRes()),
                style = MaterialTheme.typography.bodySmall,
                color = Sf.colors.muted
            )
        }
        if (selected) {
            Spacer(Modifier.width(10.dp))
            Icon(
                SfIcons.Check,
                contentDescription = null,
                tint = SfPalette.Terra,
                modifier = Modifier.size(20.dp)
            )
        }
    }
}

@Composable
private fun DemoMode.Scenario.labelRes(): Int = when (this) {
    DemoMode.Scenario.CALM -> R.string.demo_scenario_calm
    DemoMode.Scenario.SOS -> R.string.demo_scenario_sos
    DemoMode.Scenario.REQUEST -> R.string.demo_scenario_request
    DemoMode.Scenario.OFFLINE -> R.string.demo_scenario_offline
}

@Composable
private fun DemoMode.Scenario.descriptionRes(): Int = when (this) {
    DemoMode.Scenario.CALM -> R.string.demo_scenario_calm_desc
    DemoMode.Scenario.SOS -> R.string.demo_scenario_sos_desc
    DemoMode.Scenario.REQUEST -> R.string.demo_scenario_request_desc
    DemoMode.Scenario.OFFLINE -> R.string.demo_scenario_offline_desc
}

@Composable
private fun DemoMode.Scenario.icon(): ImageVector = when (this) {
    DemoMode.Scenario.CALM -> SfIcons.Sun
    DemoMode.Scenario.SOS -> SfIcons.Phone
    DemoMode.Scenario.REQUEST -> SfIcons.Clock
    DemoMode.Scenario.OFFLINE -> Icons.Outlined.CloudOff
}
