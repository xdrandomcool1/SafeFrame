package com.childsafety.engine.watch

import android.content.ComponentName
import android.content.Context
import android.net.Uri
import androidx.wear.tiles.TileService
import androidx.wear.watchface.complications.datasource.ComplicationDataSourceUpdateRequester
import com.childsafety.engine.core.watch.WatchAction
import com.childsafety.engine.core.watch.WatchPaths
import com.childsafety.engine.core.watch.WatchSnapshot
import com.google.android.gms.wearable.DataEvent
import com.google.android.gms.wearable.DataEventBuffer
import com.google.android.gms.wearable.DataMapItem
import com.google.android.gms.wearable.PutDataRequest
import com.google.android.gms.wearable.Wearable
import com.google.android.gms.wearable.WearableListenerService
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.tasks.await

/** The last snapshot from the phone, kept so the app, tile and complication work offline. */
object WatchStore {
    private const val PREFS = "safeframe_watch"
    private val _state = MutableStateFlow<WatchSnapshot?>(null)
    val state: StateFlow<WatchSnapshot?> = _state.asStateFlow()

    fun load(context: Context): WatchSnapshot? {
        if (_state.value == null) {
            _state.value = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("json", null)?.let(WatchSnapshot::parse)
        }
        return _state.value
    }

    fun save(context: Context, json: String) {
        val snapshot = WatchSnapshot.parse(json) ?: return
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString("json", json).apply()
        _state.value = snapshot
        runCatching { TileService.getUpdater(context).requestUpdate(SafeFrameTileService::class.java) }
        runCatching {
            ComplicationDataSourceUpdateRequester
                .create(context, ComponentName(context, MinutesComplicationService::class.java))
                .requestUpdateAll()
        }
    }

    /** Reads the phone's current state item (on app start; the listener covers changes). */
    suspend fun refresh(context: Context) {
        runCatching {
            val uri = Uri.Builder().scheme(PutDataRequest.WEAR_URI_SCHEME).path(WatchPaths.STATE).build()
            val items = Wearable.getDataClient(context).getDataItems(uri, com.google.android.gms.wearable.DataClient.FILTER_LITERAL).await()
            try {
                items.forEach { item -> DataMapItem.fromDataItem(item).dataMap.getString("json")?.let { save(context, it) } }
            } finally {
                items.release()
            }
        }
    }

    /** Sends an action to the phone; false when no phone is connected. */
    suspend fun send(context: Context, action: WatchAction): Boolean = runCatching {
        val nodes = Wearable.getNodeClient(context).connectedNodes.await()
        nodes.forEach { node ->
            Wearable.getMessageClient(context).sendMessage(node.id, WatchPaths.ACTION, action.toJson().toByteArray(Charsets.UTF_8)).await()
        }
        nodes.isNotEmpty()
    }.getOrDefault(false)
}

class StateListenerService : WearableListenerService() {
    override fun onDataChanged(events: DataEventBuffer) {
        events.forEach { e ->
            if (e.type == DataEvent.TYPE_CHANGED && e.dataItem.uri.path == WatchPaths.STATE) {
                DataMapItem.fromDataItem(e.dataItem).dataMap.getString("json")?.let { WatchStore.save(applicationContext, it) }
            }
        }
    }
}
