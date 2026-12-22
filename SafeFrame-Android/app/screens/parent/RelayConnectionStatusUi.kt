package com.childsafety.engine.ui.parent

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Handler
import android.os.Looper
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.childsafety.engine.R
import com.childsafety.engine.ui.components.GroupRow
import com.childsafety.engine.ui.components.InsetGroup
import com.childsafety.engine.ui.components.cardEnter
import com.childsafety.engine.ui.components.cardExit
import com.childsafety.engine.ui.components.rememberReduceMotion
import com.childsafety.engine.ui.theme.Sf

/**
 * True only when the active network has a validated internet capability. If the state cannot be
 * read at all it answers true, so the parent is never told the phone is offline when it is not.
 */
internal fun hasValidatedInternet(context: Context): Boolean {
    val manager = context.getSystemService(ConnectivityManager::class.java) ?: return true
    val caps = manager.getNetworkCapabilities(manager.activeNetwork) ?: return false
    return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
        caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
}

/**
 * 2.19.0: whether this phone has validated internet, live (default-network callback on the main
 * thread, unregistered when the screen leaves). Errs towards "online": if the state cannot be read
 * the parent is never told the phone is offline when it is not.
 */
@Composable
fun rememberOnline(): Boolean {
    val context = LocalContext.current
    // 4.0.8 demo mode: the OFFLINE scenario forces the banner even with perfect internet.
    // Collected as a state so switching scenarios recomposes at once.
    val demoScenario by com.childsafety.engine.ui.DemoMode.scenario.collectAsStateWithLifecycle()
    val demoForcedOffline = com.childsafety.engine.ui.DemoMode.active &&
        demoScenario == com.childsafety.engine.ui.DemoMode.Scenario.OFFLINE
    var online by remember { mutableStateOf(hasValidatedInternet(context)) }
    DisposableEffect(context) {
        val manager = context.getSystemService(ConnectivityManager::class.java)
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                online = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                    caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
            }
            override fun onLost(network: Network) {
                online = hasValidatedInternet(context)
            }
        }
        val registered = manager != null && runCatching {
            manager.registerDefaultNetworkCallback(callback, Handler(Looper.getMainLooper()))
        }.isSuccess
        onDispose { if (registered) runCatching { manager?.unregisterNetworkCallback(callback) } }
    }
    return if (demoForcedOffline) false else online
}

/**
 * 2.19.0: "Ez a telefon most nincs interneten" on "Ma": the figures below are the last ones the
 * child's phone sent, and what the parent changes now goes out with the next connection (the
 * outbox keeps it). Unfolds when the connection drops and folds away when it is back.
 */
@Composable
fun ColumnScope.OfflineNotice(online: Boolean) {
    val reduce = rememberReduceMotion()
    AnimatedVisibility(visible = !online, enter = cardEnter(reduce), exit = cardExit(reduce)) {
        InsetGroup {
            GroupRow(
                title = stringResource(R.string.day19_offline_title),
                subtitle = stringResource(R.string.day19_offline_body),
                icon = Icons.Outlined.CloudOff,
                iconTint = Sf.colors.attention
            )
        }
    }
}
