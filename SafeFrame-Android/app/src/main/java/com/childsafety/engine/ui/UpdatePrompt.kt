package com.childsafety.engine.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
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

    @Composable
    fun Action(text: String, color: androidx.compose.ui.graphics.Color = Sf.colors.accent, onClick: () -> Unit) =
        TextButton(onClick = onClick) { Text(text, color = color) }

    val later: @Composable () -> Unit = { Action(stringResource(R.string.update_later), Sf.colors.secondary) { AppUpdater.dismiss() } }

    when (val s = state) {
        State.Idle -> Unit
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
                    AppUpdater.Reason.DOWNLOAD -> R.string.update_failed_download
                    AppUpdater.Reason.VERIFY -> R.string.update_failed_verify
                    AppUpdater.Reason.INSTALL -> R.string.update_failed_install
                }
            ),
            confirm = { Action("OK") { AppUpdater.dismiss() } }
        )
    }
}

@Composable
private fun UpdateDialog(
    title: String,
    text: String,
    confirm: @Composable () -> Unit,
    dismiss: (@Composable () -> Unit)? = null,
    progress: Float? = null,
    indeterminate: Boolean = false
) {
    AlertDialog(
        // Only the buttons close it: a stray tap outside should not hide a running update.
        onDismissRequest = {},
        properties = DialogProperties(dismissOnClickOutside = false),
        containerColor = SfPalette.Sheet,
        title = { Text(title) },
        text = {
            Column {
                Text(text)
                if (progress != null || indeterminate) {
                    val modifier = Modifier.fillMaxWidth().padding(top = 16.dp)
                    if (progress != null) {
                        LinearProgressIndicator(progress = { progress }, modifier = modifier, color = Sf.colors.accent)
                    } else {
                        LinearProgressIndicator(modifier = modifier, color = Sf.colors.accent)
                    }
                }
            }
        },
        confirmButton = confirm,
        dismissButton = dismiss
    )
}
