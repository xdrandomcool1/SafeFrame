package com.childsafety.engine.keyboard

import android.content.Context
import android.content.SharedPreferences
import com.childsafety.engine.ChildSafetyApplication

/**
 * The keyboard's typing preferences (Beállítások → Billentyűzet, or the gear on the keyboard). They
 * only change how typing feels; nothing here touches the safety nudges (those are the parent's,
 * `FamilyStore.keyboardNudges`). Stored on this phone only.
 *
 * 3.7.10: Direct-Boot safe so [SafeFrameKeyboardService] can run immediately after reboot (even on
 * the lock screen before first unlock) without falling back to Gboard. While locked, preferences
 * are read from device-protected storage; once unlocked, normal credential-encrypted prefs are used
 * and typing preferences (not personal words or emoji recents) are mirrored to device-protected
 * storage for the next reboot.
 */
class KeyboardPrefs(context: Context) {
    private val app: Context = context.applicationContext
    private val unlocked: Boolean = ChildSafetyApplication.isUserUnlocked(app)
    private val devicePrefs: SharedPreferences? = runCatching {
        app.createDeviceProtectedStorageContext().getSharedPreferences(FILE, Context.MODE_PRIVATE)
    }.getOrNull()

    val prefs: SharedPreferences = if (unlocked) {
        app.getSharedPreferences(FILE, Context.MODE_PRIVATE)
    } else {
        devicePrefs ?: app.getSharedPreferences(FILE, Context.MODE_PRIVATE)
    }

    init {
        if (unlocked && devicePrefs != null) {
            mirrorNonPersonalToDeviceStorage()
        }
    }

    private fun mirrorNonPersonalToDeviceStorage() {
        val dst = devicePrefs ?: return
        runCatching {
            val e = dst.edit()
            for ((k, v) in prefs.all) {
                if (k == KEY_WORDS || k == KEY_RECENTS) continue
                when (v) {
                    is Boolean -> e.putBoolean(k, v)
                    is Int -> e.putInt(k, v)
                    is Float -> e.putFloat(k, v)
                    is Long -> e.putLong(k, v)
                    is String -> e.putString(k, v)
                }
            }
            e.apply()
        }
    }

    private fun editBoth(block: SharedPreferences.Editor.() -> Unit) {
        prefs.edit().apply(block).apply()
        val dst = devicePrefs
        if (unlocked && dst != null && dst !== prefs) {
            runCatching { dst.edit().apply(block).apply() }
        }
    }

    enum class Theme { SYSTEM, LIGHT, DARK }
    enum class OneHanded { OFF, LEFT, RIGHT }

    var haptics: Boolean by flag("haptics", true)
    var sound: Boolean by flag("sound", false)
    var keyPreview: Boolean by flag("key_preview", true)
    var numberRow: Boolean by flag("number_row", false)
    var accentRow: Boolean by flag("accent_row", false)
    var autoCap: Boolean by flag("auto_cap", true)
    var doubleSpacePeriod: Boolean by flag("double_space", true)
    var suggestions: Boolean by flag("suggestions", true)
    var autocorrect: Boolean by flag("autocorrect", true)
    var english: Boolean by flag("english", true)
    var glide: Boolean by flag("glide", true)
    var glideTrail: Boolean by flag("glide_trail", true)
    var spaceCursor: Boolean by flag("space_cursor", true)
    var deleteSwipe: Boolean by flag("delete_swipe", true)
    /** Off by default: learning the child's own words is opt-in, on this phone only, clearable. */
    var learnWords: Boolean by flag("learn_words", false)
    var clipboard: Boolean by flag("clipboard", true)

    var theme: Theme
        get() = runCatching { Theme.valueOf(prefs.getString("theme", null) ?: "SYSTEM") }.getOrDefault(Theme.SYSTEM)
        set(v) = editBoth { putString("theme", v.name) }
    var oneHanded: OneHanded
        get() = runCatching { OneHanded.valueOf(prefs.getString("one_handed", null) ?: "OFF") }.getOrDefault(OneHanded.OFF)
        set(v) = editBoth { putString("one_handed", v.name) }
    /** Key height scale, 0.8–1.3 (Gboard's "Billentyűzet magassága"). */
    var heightScale: Float
        get() = prefs.getFloat("height", 1f).coerceIn(0.8f, 1.3f)
        set(v) = editBoth { putFloat("height", v.coerceIn(0.8f, 1.3f)) }
    var longPressMs: Int
        get() = prefs.getInt("long_press_ms", 300).coerceIn(150, 700)
        set(v) = editBoth { putInt("long_press_ms", v.coerceIn(150, 700)) }

    // --- personal words and emoji recents: on this phone only, cleared by "clearPersonal" ---

    fun userWords(): Map<String, Int> {
        if (!unlocked) return emptyMap()
        return prefs.getStringSet(KEY_WORDS, emptySet()).orEmpty().mapNotNull { e ->
            val i = e.lastIndexOf('|')
            if (i <= 0) null else e.substring(0, i) to (e.substring(i + 1).toIntOrNull() ?: 1)
        }.toMap()
    }

    fun learn(word: String) {
        if (!unlocked || !learnWords) return
        val w = word.lowercase().trim()
        if (w.length < 2 || w.length > 30 || w.any { it.isDigit() }) return
        val map = userWords().toMutableMap()
        map[w] = (map[w] ?: 0) + 1
        // At most 500 words; the least used go first.
        val kept = map.entries.sortedByDescending { it.value }.take(500)
        prefs.edit().putStringSet(KEY_WORDS, kept.map { "${it.key}|${it.value}" }.toSet()).apply()
    }

    fun emojiRecents(): List<String> =
        if (!unlocked) emptyList() else prefs.getString(KEY_RECENTS, "").orEmpty().split(' ').filter { it.isNotEmpty() }

    fun addEmojiRecent(e: String) {
        if (!unlocked) return
        val list = (listOf(e) + emojiRecents().filter { it != e }).take(32)
        prefs.edit().putString(KEY_RECENTS, list.joinToString(" ")).apply()
    }

    /** "Saját szavak és emoji-előzmények törlése". */
    fun clearPersonal() {
        prefs.edit().remove(KEY_WORDS).remove(KEY_RECENTS).apply()
    }

    private fun flag(key: String, default: Boolean) = object : kotlin.properties.ReadWriteProperty<Any?, Boolean> {
        override fun getValue(thisRef: Any?, property: kotlin.reflect.KProperty<*>) = prefs.getBoolean(key, default)
        override fun setValue(thisRef: Any?, property: kotlin.reflect.KProperty<*>, value: Boolean) {
            editBoth { putBoolean(key, value) }
        }
    }

    companion object {
        const val FILE = "sf_keyboard"
        private const val KEY_WORDS = "user_words"
        private const val KEY_RECENTS = "emoji_recents"
    }
}
