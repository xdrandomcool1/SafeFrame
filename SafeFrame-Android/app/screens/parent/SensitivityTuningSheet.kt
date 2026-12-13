package com.childsafety.engine.ui.parent

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Thermostat
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.childsafety.engine.R
import com.childsafety.engine.ai.DetectionTuning
import com.childsafety.engine.family.ChildApp
import com.childsafety.engine.ui.child.GlassSheet
import com.childsafety.engine.ui.components.GlassChip
import com.childsafety.engine.ui.components.GroupRow
import com.childsafety.engine.ui.components.InsetGroup
import com.childsafety.engine.ui.components.RowDivider
import com.childsafety.engine.ui.components.SecondaryButton
import com.childsafety.engine.ui.components.ToggleRow
import com.childsafety.engine.ui.theme.Sf
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale

/**
 * 2.8.0 (idea 113): how eagerly the child's phone masks small detections. Each level maps onto the
 * detector values that are already remotely tunable ([DetectionTuning]: the size rule and the skin
 * filter, GEMINI.md §11); the per-class thresholds are never touched.
 *
 * [minSkin] is the level's skin minimum. "Bőr nélkül ne takarjon" off overrides it with 0
 * ([ParentTuning.minSkin]), so the two controls cannot contradict each other.
 */
enum class TuningLevel(val smallBoxBoost: Float, val tinyBoxMinScore: Float, val minSkin: Float) {
    LENIENT(0.10f, 0.70f, 0.15f),
    NORMAL(0.20f, 0.80f, 0.20f),
    STRICT(0.30f, 0.85f, 0.30f)
}

/**
 * The parent's tuning choice. Persisted on the parent phone only ("sf_tuning_parent") because the
 * end-to-end protocol has no field for it yet; [sendTuningToChild] is the single place that would
 * hand it to the child's phone once it does.
 */
data class ParentTuning(
    val level: TuningLevel = TuningLevel.NORMAL,
    /** "Bőr nélkül ne takarjon": false sets the skin minimum to 0. */
    val skinRequired: Boolean = true,
    /** Package names the parent marked "szigorúbb" (idea 114). */
    val strictApps: Set<String> = emptySet()
) {
    /** The skin minimum this choice asks for. */
    val minSkin: Float get() = if (skinRequired) level.minSkin else 0f

    /** The detector values this choice means, clamped exactly as the phone clamps a remote config. */
    fun asDetectionTuning(): DetectionTuning = DetectionTuning(
        smallBoxBoost = level.smallBoxBoost,
        tinyBoxMinScore = level.tinyBoxMinScore,
        minSkin = minSkin
    ).clamped()
}

/**
 * Local store for [ParentTuning] ("sf_tuning_parent"). Nothing here leaves the parent phone today:
 * see [sendTuningToChild].
 */
object ParentTuningStore {
    const val PREFS = "sf_tuning_parent"
    private const val KEY_LEVEL = "level"
    private const val KEY_SKIN = "skin_required"
    private const val KEY_STRICT_APPS = "strict_apps"

    private val _state = MutableStateFlow(ParentTuning())
    val state: StateFlow<ParentTuning> = _state.asStateFlow()

    @Volatile private var loaded = false

    /** Reads the stored choice once; safe to call from composition (one small file). */
    fun ensureLoaded(context: Context) {
        if (loaded) return
        synchronized(this) {
            if (loaded) return
            val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val level = TuningLevel.entries.firstOrNull { it.name == prefs.getString(KEY_LEVEL, null) } ?: TuningLevel.NORMAL
            _state.value = ParentTuning(
                level = level,
                skinRequired = prefs.getBoolean(KEY_SKIN, true),
                strictApps = prefs.getStringSet(KEY_STRICT_APPS, emptySet())?.toSet() ?: emptySet()
            )
            loaded = true
        }
    }

    fun setLevel(context: Context, level: TuningLevel) = write(context) { it.copy(level = level) }

    fun setSkinRequired(context: Context, required: Boolean) = write(context) { it.copy(skinRequired = required) }

    fun setAppStrict(context: Context, packageName: String, strict: Boolean) = write(context) {
        it.copy(strictApps = if (strict) it.strictApps + packageName else it.strictApps - packageName)
    }

    private fun write(context: Context, transform: (ParentTuning) -> ParentTuning) {
        ensureLoaded(context)
        val next = transform(_state.value)
        _state.value = next
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_LEVEL, next.level.name)
            .putBoolean(KEY_SKIN, next.skinRequired)
            .putStringSet(KEY_STRICT_APPS, next.strictApps)
            .apply()
        // The only place the wire would be touched; today it just returns what would be sent.
        sendTuningToChild(next)
    }
}

/**
 * 2.8.0: the one place that would carry the parent's tuning to the child's phone.
 *
 * Today it only keeps the choice local: the end-to-end `protection_update` message carries a
 * [com.childsafety.engine.family.ScreenProtection] (on/off, apps, frequency) and nothing else, and
 * the wire format must not change without the child's app. The sheet says so in plain words.
 *
 * TODO(2.9.0): needs a wire field. The smallest honest shape, reusing the relay config's names:
 *   `protection_update` → `"tuning": {"smallBoxBoost": 0.2, "tinyBoxMinScore": 0.8, "minSkin": 0.2,
 *    "confirmMargin": 0.15, "apps": {"com.example.app": {"16": 0.2, "17": 0.1}}}`
 * plus a capability flag in the child's `heartbeat` (e.g. `"tuning": true`) so the parent can stop
 * showing "Függőben". On the child side `ScreenProtection` would need a `tuning: DetectionTuning?`
 * field, applied through `DetectionTuning.clamped()` so the existing hard limits still hold.
 */
internal fun sendTuningToChild(tuning: ParentTuning): DetectionTuning {
    // Deliberately no FamilySync.send: no wire field exists yet (see the TODO above). The choice is
    // already persisted by ParentTuningStore; nothing leaves this phone, and no log line is added
    // (AGENTS.md: only [METRIC] [PerfMetrics] lines are logged). Returns exactly the values that
    // would go on the wire, so the caller and the sheet show the same numbers.
    return tuning.asDetectionTuning()
}

/**
 * 2.8.0 (ideas 113, 114): the parent's plain-language tuning sheet on the AI protection screen.
 * Reachable only from the parent view, so the parent PIN is the gate. Every change is stored on
 * this phone and marked "Függőben" until the child's app can receive it.
 */
@Composable
fun TuningSheet(
    childApps: List<ChildApp>,
    watchedApps: Set<String>,
    allApps: Boolean,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    // One small pref read, guarded (the app reads its prefs in composition elsewhere too).
    remember(context) { ParentTuningStore.ensureLoaded(context) }
    val tuning by ParentTuningStore.state.collectAsStateWithLifecycle()
    val values = tuning.asDetectionTuning()

    GlassSheet(onDismiss) {
        Text(stringResource(R.string.parent28_tuning_title), style = MaterialTheme.typography.headlineSmall, color = Sf.colors.ink)
        Spacer(Modifier.height(6.dp))
        Text(stringResource(R.string.parent28_tuning_lead), style = MaterialTheme.typography.bodyMedium, color = Sf.colors.secondary)
        Spacer(Modifier.height(16.dp))

        // The settings scroll inside a bounded region, so a long app list never clips at 1.3x font
        // scale and the sheet itself stays inside the screen.
        val maxHeight = (androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp * 0.62f).dp
        Column(Modifier.heightIn(max = maxHeight).verticalScroll(rememberScrollState())) {
            // Strictness: three choices in plain words.
            InsetGroup(
                header = stringResource(R.string.parent28_tuning_level_header),
                footer = stringResource(R.string.parent28_tuning_level_footer)
            ) {
                TuningLevel.entries.forEachIndexed { i, level ->
                    if (i > 0) RowDivider(inset = false)
                    GroupRow(
                        title = stringResource(tuningLevelLabel(level)),
                        subtitle = stringResource(tuningLevelSubtitle(level)),
                        onClick = { ParentTuningStore.setLevel(context, level) },
                        trailing = {
                            RadioButton(
                                selected = tuning.level == level,
                                onClick = null,
                                colors = RadioButtonDefaults.colors(
                                    selectedColor = Sf.colors.accent,
                                    unselectedColor = Sf.colors.secondary
                                )
                            )
                        }
                    )
                }
            }

            InsetGroup {
                ToggleRow(
                    title = stringResource(R.string.parent28_tuning_skin),
                    subtitle = stringResource(R.string.parent28_tuning_skin_sub),
                    checked = tuning.skinRequired,
                    onCheckedChange = { on -> ParentTuningStore.setSkinRequired(context, on) }
                )
                RowDivider(inset = false)
                // The heat guard is automatic on the child's phone; there is nothing to set here.
                GroupRow(
                    title = stringResource(R.string.parent28_tuning_heat),
                    subtitle = stringResource(R.string.parent28_tuning_heat_sub),
                    icon = Icons.Outlined.Thermostat,
                    value = stringResource(R.string.parent28_tuning_heat_value)
                )
            }

            Text(
                stringResource(
                    R.string.parent28_tuning_values,
                    num(values.smallBoxBoost), num(values.tinyBoxMinScore), num(values.minSkin)
                ),
                style = Sf.figure.copy(fontSize = 12.sp, lineHeight = 16.sp),
                color = Sf.colors.muted
            )
            Spacer(Modifier.height(16.dp))

            // Per app: stricter where false masks are more common.
            val candidates = remember(childApps, watchedApps, allApps) {
                (if (allApps) childApps else childApps.filter { it.packageName in watchedApps }).take(MAX_APP_ROWS)
            }
            InsetGroup(
                header = stringResource(R.string.parent28_tuning_apps_header),
                footer = stringResource(R.string.parent28_tuning_apps_footer)
            ) {
                if (candidates.isEmpty()) {
                    GroupRow(
                        title = stringResource(R.string.parent28_tuning_apps_empty),
                        subtitle = stringResource(R.string.parent28_tuning_apps_empty_sub)
                    )
                } else {
                    candidates.forEachIndexed { i, app ->
                        if (i > 0) RowDivider(inset = false)
                        val strict = app.packageName in tuning.strictApps
                        val chipLabel = stringResource(
                            if (strict) R.string.parent28_tuning_app_strict else R.string.parent28_tuning_app_normal
                        )
                        val chipA11y = stringResource(R.string.parent28_tuning_app_a11y, app.label, chipLabel)
                        GroupRow(
                            title = app.label,
                            subtitle = stringResource(R.string.parent28_tuning_pending),
                            trailing = {
                                GlassChip(
                                    text = chipLabel,
                                    selected = strict,
                                    onClick = { ParentTuningStore.setAppStrict(context, app.packageName, !strict) },
                                    modifier = Modifier.semantics { contentDescription = chipA11y }
                                )
                            }
                        )
                    }
                }
            }

            // Said plainly: nothing changes on the child's phone yet.
            InsetGroup {
                GroupRow(
                    title = stringResource(R.string.parent28_tuning_pending),
                    subtitle = stringResource(R.string.parent28_tuning_pending_note),
                    icon = Icons.Outlined.Info,
                    iconTint = Sf.colors.attention
                )
            }
            SecondaryButton(
                stringResource(R.string.parent28_tuning_close),
                onClick = onDismiss,
                modifier = Modifier.fillMaxWidth(),
                color = Sf.colors.secondary
            )
            Spacer(Modifier.height(4.dp))
            Text(
                stringResource(R.string.parent28_tuning_pin_note),
                style = MaterialTheme.typography.bodySmall,
                color = Sf.colors.muted
            )
        }
    }
}

/** At most this many apps in the sheet; the parent's watched list is usually shorter. */
private const val MAX_APP_ROWS = 30

private fun tuningLevelLabel(level: TuningLevel): Int = when (level) {
    TuningLevel.LENIENT -> R.string.parent28_tuning_lenient
    TuningLevel.NORMAL -> R.string.parent28_tuning_normal
    TuningLevel.STRICT -> R.string.parent28_tuning_strict
}

private fun tuningLevelSubtitle(level: TuningLevel): Int = when (level) {
    TuningLevel.LENIENT -> R.string.parent28_tuning_lenient_sub
    TuningLevel.NORMAL -> R.string.parent28_tuning_normal_sub
    TuningLevel.STRICT -> R.string.parent28_tuning_strict_sub
}

/** "0.20" with a dot in every language: these are technical values, shown in mono. */
private fun num(v: Float): String = String.format(Locale.US, "%.2f", v)
