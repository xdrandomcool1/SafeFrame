package com.childsafety.engine.ui.parent

import android.content.Context
import android.text.format.DateUtils
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.childsafety.engine.R
import com.childsafety.engine.family.DeviceRole
import com.childsafety.engine.family.FamilyState
import com.childsafety.engine.security.ParentalSecurityManager
import com.childsafety.engine.sync.FamilySync
import com.childsafety.engine.sync.PinSync
import com.childsafety.engine.sync.SyncRunner
import com.childsafety.engine.ui.components.CapsuleButton
import com.childsafety.engine.ui.components.GroupRow
import com.childsafety.engine.ui.components.InsetGroup
import com.childsafety.engine.ui.components.RowDivider
import com.childsafety.engine.ui.rememberHaptics
import com.childsafety.engine.ui.theme.Sf
import com.childsafety.engine.ui.theme.SfPalette
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Settings → "Ellenőrzés": whether this phone talks to the relay, when the shared PIN was set and
 * when the child's position last arrived, plus "Szinkron most" (PIN + one sync round).
 */
@Composable
fun DiagnosticsSection(state: FamilyState) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val haptics = rememberHaptics()
    var refresh by remember { mutableLongStateOf(0L) }
    var busy by remember { mutableStateOf(false) }
    var lastSync by remember { mutableLongStateOf(0L) }
    var pinAt by remember { mutableLongStateOf(0L) }
    LaunchedEffect(refresh) {
        withContext(Dispatchers.IO) {
            lastSync = context.getSharedPreferences("safeframe_sync_meta", Context.MODE_PRIVATE).getLong("last_sync_ok", 0L)
            pinAt = runCatching { ParentalSecurityManager(context.applicationContext).pinSetAt() }.getOrDefault(0L)
        }
    }
    val now = System.currentTimeMillis()
    fun ago(t: Long) = DateUtils.getRelativeTimeSpanString(t, now, DateUtils.MINUTE_IN_MILLIS).toString()

    InsetGroup(header = stringResource(R.string.diag_header)) {
        Row(
            stringResource(R.string.diag_server),
            ok = FamilySync.isPaired && now - lastSync < 120_000,
            detail = if (lastSync > 0) stringResource(R.string.diag_last, ago(lastSync)) else stringResource(R.string.diag_never)
        )
        RowDivider()
        Row(
            stringResource(R.string.diag_pin),
            ok = pinAt > 0,
            detail = if (pinAt > 0) stringResource(R.string.diag_pin_set, ago(pinAt)) else stringResource(R.string.diag_pin_none)
        )
        if (state.role == DeviceRole.PARENT) {
            RowDivider()
            val loc = state.location
            Row(
                stringResource(R.string.diag_location),
                ok = loc != null && now - loc.atMillis < 15 * 60_000L,
                detail = if (loc != null) stringResource(R.string.diag_last, ago(loc.atMillis)) else stringResource(R.string.diag_location_none)
            )
        }
    }
    CapsuleButton(
        stringResource(if (busy) R.string.diag_sending else R.string.diag_sync_now),
        onClick = {
            if (busy) return@CapsuleButton
            busy = true
            scope.launch {
                withContext(Dispatchers.IO) { PinSync.send(context) }
                SyncRunner.run(context)
                busy = false
                haptics.success()
                refresh++
            }
        },
        modifier = Modifier.fillMaxWidth().padding(bottom = 20.dp)
    )
}

@Composable
private fun Row(title: String, ok: Boolean, detail: String) {
    GroupRow(
        title = title, subtitle = detail,
        icon = if (ok) Icons.Outlined.CheckCircle else Icons.Outlined.ErrorOutline,
        iconTint = if (ok) Sf.colors.ok else Sf.colors.attention
    )
}
