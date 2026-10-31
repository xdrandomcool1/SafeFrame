package com.childsafety.engine.ui

import android.content.res.Configuration
import androidx.compose.runtime.Composable
import androidx.compose.ui.tooling.preview.Preview
import com.childsafety.engine.family.Agreement
import com.childsafety.engine.family.DeviceRole
import com.childsafety.engine.family.FamilyState
import com.childsafety.engine.family.RequestStatus
import com.childsafety.engine.family.SafetySignal
import com.childsafety.engine.family.Severity
import com.childsafety.engine.family.SignalCategory
import com.childsafety.engine.family.TimeRequest
import com.childsafety.engine.ui.child.ChildTodayScreen
import com.childsafety.engine.ui.child.TransparencyScreen
import com.childsafety.engine.ui.parent.AgreementScreen
import com.childsafety.engine.ui.parent.LimitsScreen
import com.childsafety.engine.ui.parent.SettingsScreen
import com.childsafety.engine.ui.parent.TodayScreen
import com.childsafety.engine.ui.theme.Aurora
import com.childsafety.engine.ui.theme.AuroraBackground
import com.childsafety.engine.ui.theme.SafeFrameTheme

private val now = System.currentTimeMillis()

private val sample = FamilyState(
    onboarded = true,
    role = DeviceRole.CHILD,
    childName = "Bence",
    agreement = Agreement(
        listOf(
            "Hétköznap legfeljebb 2 óra a telefonon.",
            "Este 9 után a telefon a nappaliban alszik.",
            "Ha valaki bánt vagy titkolózást kér, szólok egy felnőttnek."
        ),
        parentConfirmedAt = now
    ),
    signals = listOf(
        SafetySignal(SignalCategory.BULLYING, Severity.HIGH, now - 40 * 60_000L),
        SafetySignal(SignalCategory.PERSONAL_DATA, Severity.MEDIUM, now - 3 * 3_600_000L),
        SafetySignal(SignalCategory.LIMIT_REACHED, Severity.LOW, now - 26 * 3_600_000L)
    ),
    requests = listOf(TimeRequest(1, 15, now - 5 * 60_000L, RequestStatus.PENDING))
)

@Composable
@Suppress("UNUSED_PARAMETER")
private fun Themed(dark: Boolean, content: @Composable () -> Unit) = SafeFrameTheme {
    AuroraBackground(Aurora.Parent) { content() }
}

@Preview(name = "Ma (szülő)", showSystemUi = true, locale = "hu")
@Composable
private fun TodayPreview() = Themed(false) { TodayScreen(sample, PreviewActions()) }

@Preview(name = "Ma (szülő, sötét)", showSystemUi = true, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun TodayDarkPreview() = Themed(true) { TodayScreen(sample, PreviewActions()) }

@Preview(name = "Ma (szülő, 1.3x)", showSystemUi = true, fontScale = 1.3f)
@Composable
private fun TodayLargeTextPreview() = Themed(false) { TodayScreen(sample, PreviewActions()) }

@Preview(name = "Korlátok", showSystemUi = true)
@Composable
private fun LimitsPreview() = Themed(false) { LimitsScreen(sample, PreviewActions()) }

@Preview(name = "Megállapodás (szülő)", showSystemUi = true)
@Composable
private fun AgreementPreview() = Themed(false) { AgreementScreen(sample, asParent = true) }

@Preview(name = "Beállítások", showSystemUi = true)
@Composable
private fun SettingsPreview() = Themed(false) { SettingsScreen(sample, PreviewActions(), onLeaveParentMode = {}) }

@Preview(name = "Ma (gyerek)", showSystemUi = true)
@Composable
private fun ChildTodayPreview() = Themed(false) { ChildTodayScreen(sample, PreviewActions(), onOpenParentMode = {}) }

@Preview(name = "Mit lát a SafeFrame?", showSystemUi = true)
@Composable
private fun TransparencyPreview() = Themed(false) { TransparencyScreen(sample) }

@Preview(name = "Mit lát? (EN, sötét)", showSystemUi = true, locale = "en", uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun TransparencyEnDarkPreview() = Themed(true) { TransparencyScreen(sample) }

@Preview(name = "Ma (szülő, RTL)", showSystemUi = true, locale = "ar")
@Composable
private fun TodayRtlPreview() = Themed(true) { TodayScreen(sample, PreviewActions()) }

@Preview(name = "Ma (gyerek, 1.3x)", showSystemUi = true, fontScale = 1.3f)
@Composable
private fun ChildTodayLargeTextPreview() = Themed(true) { ChildTodayScreen(sample, PreviewActions(), onOpenParentMode = {}) }
