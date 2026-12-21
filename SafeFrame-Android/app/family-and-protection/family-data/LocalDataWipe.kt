package com.childsafety.engine.family

import android.content.Context
import com.childsafety.engine.sync.ParentAccount
import com.childsafety.engine.sync.ParentProfile
import java.io.File

/**
 * 4.0.3: what "Minden adat törlése" erases beside the family store, the PIN and the pairing keys.
 * Until 4.0.2 the saved account state, the weekly summary, held notifications, the keyboard's learned
 * words and the map pictures of the child's position stayed on the phone.
 *
 * Only plain names live here, so a new preference file that holds family data has to be added by
 * hand. Device facts without personal data (model thread measurement, remote config, native crash
 * guard, interface guard) are kept on purpose.
 */
object LocalDataWipe {

    val PREFERENCE_FILES: List<String> = listOf(
        "safeframe_account", ParentProfile.PREFS_FILE, "safeframe_sync_meta", "safeframe_warn_steps", "safeframe_coverage",
        "safeframe_location_throttle", "safeframe_parent_widgets",
        "sf_quiet_held", "sf_quiet_hours", "sf_daily_digest", "sf_weekly_summary", "sf_tuning_parent",
        "sf_sos_widget_state", "sf_false_mask", "sf_dns_remind", "sf_remind_throttle",
        KEYBOARD_FILE
    )

    /** Under the cache folder: map pictures and tiles show where the child was. */
    val CACHE_FOLDERS: List<String> = listOf("widget_maps", "osmdroid")

    private const val KEYBOARD_FILE = "sf_keyboard"

    /** Blocking (files); call it off the main thread. One failing store never stops the others. */
    fun run(context: Context) {
        val app = context.applicationContext
        for (name in PREFERENCE_FILES) {
            runCatching { app.getSharedPreferences(name, Context.MODE_PRIVATE).edit().clear().commit() }
        }
        runCatching {
            app.createDeviceProtectedStorageContext()
                .getSharedPreferences(KEYBOARD_FILE, Context.MODE_PRIVATE).edit().clear().commit()
        }
        for (name in CACHE_FOLDERS) runCatching { File(app.cacheDir, name).deleteRecursively() }
        runCatching { com.childsafety.engine.widget.ParentLocationMap.forgetAll() }
        runCatching { ParentAccount.load(app) } // the cleared state, so no "Belépve" is left on screen
        runCatching { ParentProfile.load(app) } // the cleared name/completion state must leave the gate too
    }
}
