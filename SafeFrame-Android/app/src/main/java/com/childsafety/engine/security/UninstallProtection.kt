package com.childsafety.engine.security

import android.app.admin.DeviceAdminReceiver
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import com.childsafety.engine.R
import com.childsafety.engine.family.DeviceRole
import com.childsafety.engine.family.FamilyStore
import com.childsafety.engine.family.Severity
import com.childsafety.engine.family.SignalCategory
import com.childsafety.engine.sync.FamilySync

/**
 * Uninstall protection on the child's phone: while SafeFrame is an active device admin, Android
 * will not uninstall it. It uses no admin policy at all (no locking, no wiping, nothing hidden);
 * Android always lets the user switch it off in Settings → Security → Device admin apps, so the
 * parent is told when that happens (a PROTECTION_OFF signal). The parent turns it off from the
 * PIN-protected parent view, and "Minden adat törlése" turns it off too.
 */
object UninstallProtection {

    fun component(context: Context) = ComponentName(context, AdminReceiver::class.java)

    fun isActive(context: Context): Boolean =
        context.getSystemService(DevicePolicyManager::class.java)?.isAdminActive(component(context)) == true

    /** The system screen that asks to activate the admin, with SafeFrame's explanation. */
    fun activationIntent(context: Context): Intent = Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN)
        .putExtra(DevicePolicyManager.EXTRA_DEVICE_ADMIN, component(context))
        .putExtra(DevicePolicyManager.EXTRA_ADD_EXPLANATION, context.getString(R.string.protect_admin_explanation))

    /** Parent view (behind the PIN) or erase: allowed, and not reported as tampering. */
    fun deactivate(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putLong(KEY_EXPECTED_OFF, System.currentTimeMillis()).apply()
        runCatching { context.getSystemService(DevicePolicyManager::class.java)?.removeActiveAdmin(component(context)) }
    }

    internal fun expectedOff(context: Context): Boolean {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val at = prefs.getLong(KEY_EXPECTED_OFF, 0L)
        prefs.edit().remove(KEY_EXPECTED_OFF).apply()
        return System.currentTimeMillis() - at < 60_000L
    }

    private const val PREFS = "safeframe_protection"
    private const val KEY_EXPECTED_OFF = "expected_off_at"
}

class AdminReceiver : DeviceAdminReceiver() {

    /** Shown by Android before the user confirms switching it off. */
    override fun onDisableRequested(context: Context, intent: Intent): CharSequence =
        context.getString(R.string.protect_disable_warning)

    override fun onDisabled(context: Context, intent: Intent) {
        val app = context.applicationContext
        if (UninstallProtection.expectedOff(app)) return
        FamilyStore.init(app)
        FamilySync.init(app)
        if (FamilyStore.state.value.role != DeviceRole.CHILD) return
        // Category and time only, like every other signal; it goes out with the next sync.
        FamilyStore.recordSignal(SignalCategory.PROTECTION_OFF, Severity.HIGH)
        FamilySync.syncNow()
    }
}
