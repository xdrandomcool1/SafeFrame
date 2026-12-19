package com.childsafety.engine.widget

import android.app.Activity
import android.appwidget.AppWidgetManager
import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.size
import androidx.lifecycle.lifecycleScope
import com.childsafety.engine.R
import com.childsafety.engine.family.DeviceRole
import com.childsafety.engine.family.FamilyStore
import com.childsafety.engine.sync.FamilySync
import com.childsafety.engine.ui.components.GroupRow
import com.childsafety.engine.ui.components.InsetGroup
import com.childsafety.engine.ui.components.Page
import com.childsafety.engine.ui.components.RowDivider
import com.childsafety.engine.ui.theme.SafeFrameTheme
import com.childsafety.engine.ui.theme.ScreenBackground
import com.childsafety.engine.ui.theme.Sf
import com.childsafety.engine.ui.theme.SfIcons
import kotlinx.coroutines.launch

/**
 * 3.7.6: "Melyik gyerek?" for one parent widget (location, week, requests and alerts, and the
 * time widget's parent mode). Stores `appWidgetId → familyId` (or "Mindegyik gyerek" for the
 * requests and alerts widget) in [ParentWidgetPrefs] and redraws every widget.
 *
 * Declared with `widgetFeatures="reconfigurable|configuration_optional"`: from Android 12 a new
 * widget is placed with its default and this opens from the widget's long-press menu. Older
 * launchers open it when the widget is placed; the result is OK from the start, so going back
 * keeps the widget with its default instead of removing it.
 */
class ParentWidgetConfigActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val appWidgetId = intent?.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
            ?: AppWidgetManager.INVALID_APPWIDGET_ID
        val result = Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)
        setResult(Activity.RESULT_OK, result)

        // Only a widget of this app: the activity is exported for the launcher, nobody else.
        val info = runCatching { AppWidgetManager.getInstance(this).getAppWidgetInfo(appWidgetId) }.getOrNull()
        if (appWidgetId == AppWidgetManager.INVALID_APPWIDGET_ID || info == null || info.provider.packageName != packageName) {
            setResult(Activity.RESULT_CANCELED, result)
            finish()
            return
        }
        FamilyStore.init(applicationContext)
        FamilySync.init(applicationContext)
        val s = FamilyStore.state.value
        val isParent = s.onboarded && s.role == DeviceRole.PARENT
        val children = if (isParent) ParentWidgetChildren.all().filter { it.familyId != null } else emptyList()
        // Before Android 12 the launcher opens this on every placement: nothing to choose = no screen.
        if (!isParent || (Build.VERSION.SDK_INT < Build.VERSION_CODES.S && children.size <= 1)) {
            finish()
            return
        }

        val receiver = info.provider.className
        val allowAll = receiver == ParentAlertsWidgetReceiver::class.java.name
        val followsSelection = receiver == SafeFrameWidgetReceiver::class.java.name
        val store = ParentWidgetPrefs.choices(this)
        val default = when {
            allowAll -> WidgetChildDefault.ALL
            followsSelection -> WidgetChildDefault.SELECTED
            else -> WidgetChildDefault.FIRST
        }
        val current = store.target(appWidgetId, children.mapNotNull { it.familyId }, allowAll, default)
        val defaultName = getString(R.string.child_default_name)

        setContent {
            SafeFrameTheme {
                ScreenBackground {
                    var chosen by remember { mutableStateOf(current) }
                    ConfigScreen(
                        children = children.map { (it.familyId ?: "") to it.state.childName.ifBlank { defaultName } },
                        allowAll = allowAll,
                        followsSelection = followsSelection,
                        chosen = chosen,
                        onPick = { target ->
                            chosen = target
                            store.set(
                                appWidgetId,
                                when (target) {
                                    WidgetChildTarget.AllChildren -> WidgetChildChoiceStore.ALL
                                    WidgetChildTarget.FollowSelected -> null
                                    is WidgetChildTarget.Child -> target.familyId
                                }
                            )
                            val app = applicationContext
                            lifecycleScope.launch {
                                runCatching { SafeFrameWidget.updateAllNow(app) }
                                setResult(Activity.RESULT_OK, result)
                                finish()
                            }
                        },
                        onClose = { finish() }
                    )
                }
            }
        }
    }
}

@Composable
private fun ConfigScreen(
    children: List<Pair<String, String>>,
    allowAll: Boolean,
    followsSelection: Boolean,
    chosen: WidgetChildTarget,
    onPick: (WidgetChildTarget) -> Unit,
    onClose: () -> Unit
) {
    val check: @Composable () -> Unit = {
        Icon(SfIcons.Check, contentDescription = null, tint = Sf.colors.accent, modifier = Modifier.size(20.dp))
    }
    Page(
        title = stringResource(R.string.pwidget_config_title),
        subtitle = stringResource(R.string.pwidget_config_subtitle),
        backLabel = stringResource(R.string.close),
        onBack = onClose,
        modifier = Modifier.statusBarsPadding()
    ) {
        if (children.isEmpty()) {
            Text(stringResource(R.string.pwidget_config_none), style = MaterialTheme.typography.bodyLarge, color = Sf.colors.secondary)
            return@Page
        }
        InsetGroup {
            var first = true
            if (allowAll) {
                GroupRow(
                    title = stringResource(R.string.pwidget_config_all),
                    subtitle = stringResource(R.string.pwidget_config_all_sub),
                    onClick = { onPick(WidgetChildTarget.AllChildren) },
                    trailing = if (chosen == WidgetChildTarget.AllChildren) check else null
                )
                first = false
            }
            if (followsSelection) {
                GroupRow(
                    title = stringResource(R.string.pwidget_config_selected),
                    subtitle = stringResource(R.string.pwidget_config_selected_sub),
                    onClick = { onPick(WidgetChildTarget.FollowSelected) },
                    trailing = if (chosen == WidgetChildTarget.FollowSelected) check else null
                )
                first = false
            }
            for ((familyId, name) in children) {
                if (!first) RowDivider(inset = false)
                first = false
                val target = WidgetChildTarget.Child(familyId)
                GroupRow(
                    title = name,
                    onClick = { onPick(target) },
                    trailing = if (chosen == target) check else null
                )
            }
        }
    }
}
