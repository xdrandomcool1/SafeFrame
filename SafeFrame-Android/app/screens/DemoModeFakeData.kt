package com.childsafety.engine.ui

import com.childsafety.engine.family.ChildApp
import com.childsafety.engine.family.ChildLocation
import com.childsafety.engine.family.ChildStatus
import com.childsafety.engine.family.DeviceRole
import com.childsafety.engine.family.FamilyState
import com.childsafety.engine.family.FamilyStore
import com.childsafety.engine.family.LimitPolicy
import com.childsafety.engine.family.RequestKind
import com.childsafety.engine.family.RequestReason
import com.childsafety.engine.family.RequestStatus
import com.childsafety.engine.family.SafetySignal
import com.childsafety.engine.family.ScanFrequency
import com.childsafety.engine.family.ScreenProtection
import com.childsafety.engine.family.Severity
import com.childsafety.engine.family.SignalCategory
import com.childsafety.engine.family.SosIncident
import com.childsafety.engine.family.SosIncidentState
import com.childsafety.engine.family.SosIncidentStatus
import com.childsafety.engine.family.SosResponse
import com.childsafety.engine.family.SosResponseEvent
import com.childsafety.engine.family.TimeRequest
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Debug builds only (`--ez sf_demo true`, MainActivity): sample family state for screenshots and
 * demos, shown as if the phones were paired. Never set in release builds.
 *
 * 4.0.8 demo scenario selector: while [active] is true a floating overlay ([DemoScenarioOverlay])
 * lets the exhibitor switch between four pre-wired states with one tap. Every switch is a pure
 * in-memory mutation through [FamilyStore.updateMemoryOnly] — nothing is written to
 * SharedPreferences, so an app restart returns to the real family state and a demo tap never
 * overwrites real family data on disk. [deactivate] restores the real state from disk at once.
 */
object DemoMode {
    @Volatile
    var active: Boolean = false

    /** The role the demo family uses; MainActivity sets it from the `sf_role` intent extra. */
    @Volatile
    var demoRole: DeviceRole = DeviceRole.PARENT

    /** The four demo states the overlay switches between. [CALM] is the base the others build on. */
    enum class Scenario {
        /** Everything fine: protection running, no open request, no SOS, coveredToday counts. */
        CALM,
        /** An active SOS 2.0 incident plus the legacy SOS signal; the map is in SOS focus. */
        SOS,
        /** An open time request and a pause request waiting for the parent's answer. */
        REQUEST,
        /** The relay is unreachable: offline banner, stale heartbeat, honest pending states. */
        OFFLINE
    }

    private val _scenario = MutableStateFlow(Scenario.CALM)
    /** The scenario currently shown; the overlay, the usage feed and the offline banner read this. */
    val scenario: StateFlow<Scenario> = _scenario.asStateFlow()

    /** Today's usage minutes the demo feed reports (MainActivity reads this instead of the real one). */
    @Volatile
    var demoUsageMinutes: Int = 84
        private set

    /**
     * Applies [next] as an in-memory-only mutation of the selected child's [FamilyState].
     * The base is always the calm demo family (Bence), so switching between scenarios never
     * accumulates leftovers from the previous one. Safe to call from any thread; no-op when
     * [active] is false. The OFFLINE scenario additionally forces the offline banner on "Ma"
     * (rememberOnline reads [scenario]), so it shows even with perfect internet.
     */
    @Synchronized
    fun applyScenario(next: Scenario) {
        if (!active) return
        val now = System.currentTimeMillis()
        _scenario.value = next
        demoUsageMinutes = if (next == Scenario.REQUEST) 112 else 84
        FamilyStore.updateMemoryOnly { current -> withScenario(baseState(current, now), next, now) }
    }

    /**
     * Leaves demo mode: hides the overlay and restores the real family state from disk
     * ([FamilyStore.reloadFromDisk]), so the phone returns to normal operation without a restart.
     * Memory only; nothing was ever written during the demo.
     */
    @Synchronized
    fun deactivate() {
        active = false
        _scenario.value = Scenario.CALM
        FamilyStore.reloadFromDisk()
    }

    /**
     * The calm demo family every scenario starts from: the same shape the original `sf_demo`
     * seed built (Bence, paired, protection on, a week of minutes, the child's apps), kept here
     * so a scenario switch is a single deterministic transform instead of diffs against whatever
     * the previous tap left. Fields the base does not set keep their current values.
     */
    private fun baseState(current: FamilyState, now: Long): FamilyState = current.copy(
        onboarded = true,
        role = demoRole,
        childName = "Bence",
        signals = listOf(
            SafetySignal(SignalCategory.EXPLICIT_IMAGE, Severity.MEDIUM, now - 95 * 60_000L),
            SafetySignal(SignalCategory.PERSONAL_DATA, Severity.MEDIUM, now - 4 * 3_600_000L),
            SafetySignal(SignalCategory.LIMIT_REACHED, Severity.LOW, now - 26 * 3_600_000L)
        ),
        // CALM is genuinely calm: every signal already seen, no unread dot.
        signalsSeenAt = now,
        requests = emptyList(),
        sosIncidents = emptyList(),
        child = ChildStatus(
            lastSeenAt = now - 3 * 60_000L, batteryPct = 55, charging = false,
            versionCode = com.childsafety.engine.BuildConfig.VERSION_CODE,
            versionName = com.childsafety.engine.BuildConfig.VERSION_NAME,
            week = listOf(95, 70, 130, 60, 110, 150, 84), coveredToday = 3
        ),
        childUsageAccess = true,
        childProtectionRunning = true,
        location = ChildLocation(47.4979, 19.0402, 24.0, 0.0, now - 60_000L),
        limits = current.limits.copy(weekendLimitMinutes = 180),
        protection = ScreenProtection(
            enabled = true,
            allApps = false,
            watchedApps = setOf("com.zhiliaoapp.musically", "com.google.android.youtube", "com.instagram.android"),
            frequency = ScanFrequency.BALANCED
        ),
        childApps = listOf(
            "com.android.chrome" to "Chrome", "com.discord" to "Discord", "com.duolingo" to "Duolingo",
            "com.instagram.android" to "Instagram", "com.mojang.minecraftpe" to "Minecraft",
            "com.roblox.client" to "Roblox", "com.snapchat.android" to "Snapchat", "com.spotify.music" to "Spotify",
            "com.zhiliaoapp.musically" to "TikTok", "com.whatsapp" to "WhatsApp", "com.google.android.youtube" to "YouTube"
        ).map { (p, l) -> ChildApp(p, l) },
        screenProtectionEnabled = true,
        coveredToday = 3,
        coveredDay = LimitPolicy.dayKey(now)
    )

    /** The delta each scenario adds on top of [base]. Pure; the store call is the only side effect. */
    private fun withScenario(base: FamilyState, scenario: Scenario, now: Long): FamilyState = when (scenario) {
        Scenario.CALM -> base

        Scenario.SOS -> {
            // Budapest, a fix the SOS signal itself carries (4.0.2: the map prefers it).
            val sosFix = ChildLocation(47.4879, 19.0399, 18.0, 1.2, now - 90_000L)
            val incidentId = "de400000-0000-4000-8000-000000000001"
            base.copy(
                signals = listOf(
                    SafetySignal(SignalCategory.SOS, Severity.HIGH, now - 90_000L, location = sosFix)
                ) + base.signals,
                // The new SOS signal must read as unseen so the tab dot and the NEW pill show.
                signalsSeenAt = now - 3_600_000L,
                sosIncidents = listOf(
                    SosIncidentState(
                        incident = SosIncident(
                            id = incidentId,
                            createdBy = "demo-child-device",
                            createdAt = now - 90_000L,
                            status = SosIncidentStatus.ACTIVE
                        ),
                        responses = listOf(
                            SosResponseEvent(
                                id = "de400000-0000-4000-8000-000000000002",
                                incidentId = incidentId,
                                senderId = "demo-parent-device",
                                senderAlias = "Anya",
                                response = SosResponse.GOING,
                                atMillis = now - 60_000L
                            )
                        )
                    )
                ),
                location = sosFix
            )
        }

        Scenario.REQUEST -> base.copy(
            requests = listOf(
                TimeRequest(
                    id = now, minutes = 25, requestedAt = now - 4 * 60_000L,
                    status = RequestStatus.PENDING,
                    reason = RequestReason.FINISH_GAME,
                    kind = RequestKind.MORE_TIME
                ),
                TimeRequest(
                    id = now + 1, minutes = 0, requestedAt = now - 90_000L,
                    status = RequestStatus.PENDING,
                    kind = RequestKind.PROTECTION_PAUSE
                )
            )
        )

        Scenario.OFFLINE -> base.copy(
            // The heartbeat is stale (> 2 h) so the honest "probably offline" row shows too,
            // and one request is still waiting — undelivered, which is what the offline banner says.
            child = base.child.copy(lastSeenAt = now - 3 * 3_600_000L),
            requests = listOf(
                TimeRequest(
                    id = now, minutes = 15, requestedAt = now - 2 * 60_000L,
                    status = RequestStatus.PENDING,
                    reason = RequestReason.HOMEWORK,
                    kind = RequestKind.MORE_TIME
                )
            )
        )
    }
}
