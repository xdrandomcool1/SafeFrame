package com.childsafety.engine.ui.onboarding

/**
 * The order of the setup steps and where a half-finished setup resumes, by step name (the names
 * of the private `Step` enum in OnboardingFlow, as persisted in `sf_onboarding_step`). Pure, so the
 * 2.14.1 → 2.15.0 migration is unit-tested (OnboardingPlanTest).
 *
 * 2.15.0: the family PIN is set once, on the child's phone (PIN + RECOVERY). The parent's phone has
 * no PIN step any more: it proves the child's PIN at pairing and keeps it from then on.
 */
object OnboardingPlan {
    const val WELCOME = "WELCOME"
    const val ROLE = "ROLE"
    const val NAME = "NAME"
    const val PROMISE = "PROMISE"
    const val PERMISSIONS = "PERMISSIONS"
    const val PIN = "PIN"
    const val RECOVERY = "RECOVERY"
    const val READY = "READY"
    const val RESTORE = "RESTORE"

    fun steps(parent: Boolean): List<String> = buildList {
        add(WELCOME); add(ROLE)
        add(NAME) // the parent names the child too; the name goes to the child's phone
        add(PROMISE); add(PERMISSIONS)
        if (!parent) { add(PIN); add(RECOVERY) }
        add(READY)
    }

    /** One row of the permissions step, in the order it is shown. */
    enum class SetupPermission {
        USAGE, LOCATION, NOTIFICATIONS, OVERLAY, KEYBOARD_ENABLED, KEYBOARD_SELECTED, BATTERY, UNINSTALL_PROTECTION
    }

    /**
     * 4.0.3: the one list behind both the permissions step and the final summary, so the two can
     * never count differently (the step showed 8, the summary 7). Notifications need asking only
     * from Android 13.
     */
    fun permissions(parent: Boolean, sdk: Int): List<SetupPermission> = SetupPermission.entries.filter {
        when (it) {
            SetupPermission.NOTIFICATIONS -> sdk >= 33
            else -> !parent
        }
    }

    /**
     * The step to resume at. RECOVERY cannot come back (the recovery code is kept as a hash only),
     * so it resumes at PIN (a fresh PIN and code, nothing is lost). A parent who stopped at the PIN
     * step under 2.14.x resumes at READY: the permissions are behind them and there is no PIN to set.
     * Restoring a parent on a new phone resumes at the role choice that leads there again.
     */
    fun resume(stored: String?, parent: Boolean): String = when (stored) {
        ROLE, NAME, PROMISE, PERMISSIONS, READY -> stored
        PIN, RECOVERY -> if (parent) READY else PIN
        RESTORE -> ROLE
        else -> WELCOME
    }
}
