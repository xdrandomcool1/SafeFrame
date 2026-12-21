package com.childsafety.engine.sync

import android.content.Context
import com.childsafety.engine.family.SosRules
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The parent's own display name and the one-time post-pairing onboarding state.
 *
 * This is deliberately separate from [ParentAccount]: signing out of Google must not erase the
 * name the parent chose, and a full LocalDataWipe clears both. The name is local profile data; it
 * is sent only as the existing optional SOS `alias`, never as a new wire field.
 */
object ParentProfile {
    data class State(val name: String = "", val completed: Boolean = false)

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    fun load(context: Context) {
        val p = prefs(context)
        _state.value = State(
            name = SosRules.cleanAlias(p.getString(KEY_NAME, "").orEmpty()).orEmpty(),
            completed = p.getBoolean(KEY_COMPLETED, false)
        )
    }

    /** Returns the cleaned name; blank input is rejected by the onboarding UI. */
    fun saveName(context: Context, raw: String): String {
        val clean = SosRules.cleanAlias(raw).orEmpty()
        prefs(context).edit().putString(KEY_NAME, clean).apply()
        load(context)
        return clean
    }

    /** Pure invariant, unit-tested without Android: a blank parent name cannot complete the gate. */
    fun canComplete(candidate: State): Boolean = candidate.name.isNotBlank()

    /** A profile cannot complete the gate while its required display name is still blank. */
    fun markCompleted(context: Context) {
        check(canComplete(state.value)) { "parent name required" }
        prefs(context).edit().putBoolean(KEY_COMPLETED, true).apply()
        load(context)
    }

    fun reset(context: Context) {
        prefs(context).edit().clear().apply()
        load(context)
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS_FILE, Context.MODE_PRIVATE)

    const val PREFS_FILE = "safeframe_parent_profile"
    private const val KEY_NAME = "parent_name"
    private const val KEY_COMPLETED = "onboarding_completed"
}
