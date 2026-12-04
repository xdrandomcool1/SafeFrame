package com.childsafety.engine.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.ui.Alignment
import com.childsafety.engine.ui.components.CapsuleButton
import com.childsafety.engine.ui.components.ProgressBar
import com.childsafety.engine.ui.components.SettlingDots
import com.childsafety.engine.ui.components.ShieldMark
import com.childsafety.engine.ui.theme.surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.childsafety.engine.BuildConfig
import com.childsafety.engine.R
import com.childsafety.engine.ui.theme.Sf
import com.childsafety.engine.ui.theme.SfPalette
import com.childsafety.engine.update.AppUpdater
import com.childsafety.engine.update.AppUpdater.State

/** The self-update's dialog over any screen (update/AppUpdater.kt); nothing while idle. */
@Composable
fun UpdatePrompt() {
    val state by AppUpdater.state.collectAsStateWithLifecycle()
    val context = LocalContext.current

    // 2.16: the action is an off-white pill, "later" a hairline one.
    @Composable
    fun Action(text: String, primary: Boolean = true, onClick: () -> Unit) =
        CapsuleButton(text, onClick = onClick, filled = primary, height = 44.dp)

    val later: @Composable () -> Unit = { Action(stringResource(R.string.update_later), primary = false) { AppUpdater.dismiss() } }

    when (val s = state) {
        State.Idle -> Unit
        State.UpToDate -> UpdateDialog(
            title = stringResource(R.string.update_uptodate_title),
            text = stringResource(R.string.update_uptodate_text, BuildConfig.VERSION_NAME),
            confirm = { Action("OK") { AppUpdater.dismiss() } }
        )
        is State.Available -> UpdateDialog(
            title = stringResource(R.string.update_available_title, s.release.versionName),
            text = stringResource(R.string.update_available_text, ((s.release.size + 999_999) / 1_000_000).toInt()),
            confirm = { Action(stringResource(R.string.update_download)) { AppUpdater.accept(context) } },
            dismiss = later
        )
        is State.Downloading -> UpdateDialog(
            title = stringResource(R.string.update_downloading_title),
            text = stringResource(R.string.update_downloading_text, s.release.versionName, (s.progress * 100).toInt()),
            progress = s.progress,
            confirm = later
        )
        is State.NeedsPermission -> UpdateDialog(
            title = stringResource(R.string.update_permission_title),
            text = stringResource(R.string.update_permission_text),
            confirm = { Action(stringResource(R.string.update_permission_open)) { AppUpdater.openInstallPermission(context) } },
            dismiss = later
        )
        is State.Installing -> UpdateDialog(
            title = stringResource(R.string.update_downloading_title),
            text = stringResource(R.string.update_installing_text, s.release.versionName),
            progress = null,
            indeterminate = true,
            confirm = {}
        )
        is State.Ready -> UpdateDialog(
            title = stringResource(R.string.update_ready_title),
            text = stringResource(R.string.update_ready_text, s.release.versionName),
            confirm = { Action(stringResource(R.string.update_install)) { AppUpdater.accept(context) } },
            dismiss = later
        )
        is State.Failed -> UpdateDialog(
            title = stringResource(R.string.update_failed_title),
            text = stringResource(
                when (s.reason) {
                    AppUpdater.Reason.CHECK -> R.string.update_failed_check
                    AppUpdater.Reason.DOWNLOAD -> R.string.update_failed_download
                    AppUpdater.Reason.VERIFY -> R.string.update_failed_verify
                    AppUpdater.Reason.INSTALL -> R.string.update_failed_install
                }
            ),
            confirm = { Action("OK") { AppUpdater.dismiss() } }
        )
    }
}

/**
 * 2.16: the update card in the site's style: a forest card with the shield, a tight title, the
 * terracotta progress lamp (it fills as the download goes; installing shows the settling dots,
 * never an endless bar) and pill buttons. Only the buttons close it.
 */
@Composable
private fun UpdateDialog(
    title: String,
    text: String,
    confirm: @Composable () -> Unit,
    dismiss: (@Composable () -> Unit)? = null,
    progress: Float? = null,
    indeterminate: Boolean = false
) {
    androidx.compose.ui.window.Dialog(
        onDismissRequest = {},
        properties = DialogProperties(dismissOnClickOutside = false, dismissOnBackPress = false)
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .surface(Sf.frameShape, raised = true)
                .padding(24.dp)
        ) {
            ShieldMark(Modifier.size(width = 22.dp, height = 25.dp), color = SfPalette.Sand)
            Spacer(Modifier.height(16.dp))
            Text(title, style = MaterialTheme.typography.headlineSmall, color = Sf.colors.ink)
            Spacer(Modifier.height(8.dp))
            Text(text, style = MaterialTheme.typography.bodyMedium, color = Sf.colors.secondary)
            if (progress != null) {
                Spacer(Modifier.height(18.dp))
                ProgressBar(progress)
            } else if (indeterminate) {
                Spacer(Modifier.height(18.dp))
                SettlingDots()
            }
            Spacer(Modifier.height(20.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End), verticalAlignment = Alignment.CenterVertically) {
                dismiss?.invoke()
                confirm()
            }
        }
    }
}