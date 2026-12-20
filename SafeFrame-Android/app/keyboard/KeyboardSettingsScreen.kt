package com.childsafety.engine.keyboard

import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.childsafety.engine.R
import com.childsafety.engine.ui.components.CapsuleButton
import com.childsafety.engine.ui.components.GroupRow
import com.childsafety.engine.ui.components.InsetGroup
import com.childsafety.engine.ui.components.Page
import com.childsafety.engine.ui.components.RowDivider
import com.childsafety.engine.ui.components.ToggleRow
import com.childsafety.engine.ui.theme.SafeFrameTheme
import com.childsafety.engine.ui.theme.ScreenBackground
import com.childsafety.engine.ui.theme.Sf

/**
 * Keyboard settings (the gear on the keyboard, the IME settings link, and Beállítások →
 * SafeFrame billentyűzet in the app). Typing preferences only: the safety nudges are the parent's
 * setting and are not here. Everything is stored on this phone (KeyboardPrefs).
 */
class KeyboardSettingsActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val prefs = KeyboardPrefs(this)
        val fromKeyboard = intent?.getBooleanExtra(EXTRA_FROM_KEYBOARD, false) == true
        setContent {
            SafeFrameTheme {
                ScreenBackground {
                    KeyboardSettingsScreen(
                        prefs = prefs,
                        showSystemInputSettingsButton = !fromKeyboard,
                        onEnable = {
                            runCatching { startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                        },
                        onClose = { finish() }
                    )
                }
            }
        }
    }

    companion object {
        const val EXTRA_FROM_KEYBOARD = "sf_from_keyboard"
    }
}

@Composable
fun KeyboardSettingsScreen(
    prefs: KeyboardPrefs,
    showSystemInputSettingsButton: Boolean = true,
    onEnable: () -> Unit,
    onClose: () -> Unit
) {
    // One counter re-reads every preference after a change (they are plain SharedPreferences).
    var version by remember { mutableIntStateOf(0) }
    var cleared by remember { mutableStateOf(false) }
    @Suppress("UNUSED_EXPRESSION") version
    fun toggle(title: Int, value: Boolean, subtitle: Int? = null, set: (Boolean) -> Unit): @Composable () -> Unit = {
        ToggleRow(
            title = stringResource(title),
            subtitle = subtitle?.let { stringResource(it) },
            checked = value,
            onCheckedChange = { set(it); version++ }
        )
    }

    Page(
        title = stringResource(R.string.kbs_title),
        backLabel = stringResource(R.string.close),
        onBack = onClose,
        modifier = Modifier.statusBarsPadding()
    ) {
        InsetGroup(header = stringResource(R.string.kbs_typing)) {
            toggle(R.string.kbs_haptics, prefs.haptics) { prefs.haptics = it }(); RowDivider()
            toggle(R.string.kbs_sound, prefs.sound) { prefs.sound = it }(); RowDivider()
            toggle(R.string.kbs_preview, prefs.keyPreview) { prefs.keyPreview = it }(); RowDivider()
            toggle(R.string.kbs_number_row, prefs.numberRow) { prefs.numberRow = it }(); RowDivider()
            toggle(R.string.kbs_accent_row, prefs.accentRow, R.string.kbs_accent_row_sub) { prefs.accentRow = it }(); RowDivider()
            toggle(R.string.kbs_auto_cap, prefs.autoCap) { prefs.autoCap = it }(); RowDivider()
            toggle(R.string.kbs_double_space, prefs.doubleSpacePeriod) { prefs.doubleSpacePeriod = it }()
        }
        InsetGroup(header = stringResource(R.string.kbs_correction), footer = stringResource(R.string.kbs_dictionary_note)) {
            toggle(R.string.kbs_suggestions, prefs.suggestions) { prefs.suggestions = it }(); RowDivider()
            toggle(R.string.kbs_autocorrect, prefs.autocorrect) { prefs.autocorrect = it }(); RowDivider()
            toggle(R.string.kbs_english, prefs.english) { prefs.english = it }(); RowDivider()
            toggle(R.string.kbs_learn, prefs.learnWords, R.string.kbs_learn_sub) { prefs.learnWords = it }(); RowDivider()
            GroupRow(
                title = stringResource(R.string.kbs_clear),
                value = if (cleared) stringResource(R.string.kbs_cleared) else null,
                onClick = { prefs.clearPersonal(); cleared = true }
            )
        }
        InsetGroup(header = stringResource(R.string.kbs_gestures)) {
            toggle(R.string.kbs_glide, prefs.glide) { prefs.glide = it }(); RowDivider()
            toggle(R.string.kbs_trail, prefs.glideTrail) { prefs.glideTrail = it }(); RowDivider()
            toggle(R.string.kbs_space_cursor, prefs.spaceCursor) { prefs.spaceCursor = it }(); RowDivider()
            toggle(R.string.kbs_delete_swipe, prefs.deleteSwipe) { prefs.deleteSwipe = it }(); RowDivider()
            toggle(R.string.kbs_clipboard, prefs.clipboard) { prefs.clipboard = it }()
        }
        InsetGroup(header = stringResource(R.string.kbs_look), footer = stringResource(R.string.kbs_privacy_footer)) {
            Choice(stringResource(R.string.kbs_theme), listOf(
                stringResource(R.string.kbs_theme_system) to KeyboardPrefs.Theme.SYSTEM,
                stringResource(R.string.kbs_theme_light) to KeyboardPrefs.Theme.LIGHT,
                stringResource(R.string.kbs_theme_dark) to KeyboardPrefs.Theme.DARK
            ), prefs.theme) { prefs.theme = it; version++ }
            RowDivider()
            Choice(stringResource(R.string.kbs_height), listOf(
                stringResource(R.string.kbs_height_small) to 0.85f,
                stringResource(R.string.kbs_height_normal) to 1f,
                stringResource(R.string.kbs_height_tall) to 1.15f,
                stringResource(R.string.kbs_height_extra) to 1.3f
            ), prefs.heightScale) { prefs.heightScale = it; version++ }
            RowDivider()
            Choice(stringResource(R.string.kbs_one_handed), listOf(
                stringResource(R.string.kbs_off) to KeyboardPrefs.OneHanded.OFF,
                stringResource(R.string.kbs_left) to KeyboardPrefs.OneHanded.LEFT,
                stringResource(R.string.kbs_right) to KeyboardPrefs.OneHanded.RIGHT
            ), prefs.oneHanded) { prefs.oneHanded = it; version++ }
            RowDivider()
            Choice(stringResource(R.string.kbs_long_press), listOf(
                "200 ms" to 200, "300 ms" to 300, "450 ms" to 450
            ), prefs.longPressMs) { prefs.longPressMs = it; version++ }
        }
        if (showSystemInputSettingsButton) {
            Spacer(Modifier.height(8.dp))
            CapsuleButton(stringResource(R.string.kbs_enable), onClick = onEnable, modifier = Modifier.fillMaxWidth())
        }
        Spacer(Modifier.height(24.dp))
    }
}

/** A labelled row of pill choices (one selected). */
@Composable
private fun <T> Choice(title: String, options: List<Pair<String, T>>, selected: T, onSelect: (T) -> Unit) {
    Text(title, color = Sf.colors.ink, modifier = Modifier.padding(start = 16.dp, top = 12.dp, end = 16.dp))
    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        options.forEach { (label, value) ->
            CapsuleButton(label, onClick = { onSelect(value) }, modifier = Modifier.weight(1f), filled = value == selected, height = 40.dp)
        }
    }
}
