package com.childsafety.engine.tiles

import android.graphics.drawable.Icon
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.childsafety.engine.R
import com.childsafety.engine.family.DeviceRole
import com.childsafety.engine.family.FamilyStore
import com.childsafety.engine.sync.FamilyActions
import com.childsafety.engine.sync.FamilySync

/**
 * Quick Settings tiles on the parent's phone: "Szünet most", "Alvásidő", "+15 perc". Each one
 * sends an encrypted quick_action to the child's phone, which enforces it. On a child phone the
 * tiles stay unavailable, so a child can never grant themselves time.
 */
abstract class QuickTile : TileService() {
    protected abstract val label: Int
    protected abstract val icon: Int

    /** Whether the action is in force right now (toggle tiles); null = a one-shot tile. */
    protected abstract fun active(now: Long): Boolean?
    protected abstract fun toggle(now: Long)

    override fun onStartListening() {
        super.onStartListening()
        render()
    }

    override fun onClick() {
        super.onClick()
        if (!usable()) return
        toggle(System.currentTimeMillis())
        render()
    }

    private fun usable(): Boolean {
        FamilyStore.init(applicationContext)
        FamilySync.init(applicationContext)
        return FamilyStore.state.value.role == DeviceRole.PARENT && FamilySync.isPaired
    }

    private fun render() {
        val tile = qsTile ?: return
        tile.label = getString(label)
        tile.icon = Icon.createWithResource(this, icon)
        if (!usable()) {
            tile.state = Tile.STATE_UNAVAILABLE
            if (Build.VERSION.SDK_INT >= 29) tile.subtitle = getString(R.string.tile_unpaired)
        } else {
            val on = active(System.currentTimeMillis())
            tile.state = if (on == true) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
            if (Build.VERSION.SDK_INT >= 29) tile.subtitle = FamilyStore.state.value.childName.ifBlank { null }
        }
        tile.updateTile()
    }
}

class PauseTile : QuickTile() {
    override val label = R.string.tile_pause
    override val icon = R.drawable.sf_ic_pause
    override fun active(now: Long) = FamilyStore.state.value.pauseUntil > now
    override fun toggle(now: Long) =
        FamilyActions.quick(if (active(now)) FamilyActions.Quick.PAUSE_END else FamilyActions.Quick.PAUSE_NOW, now)
}

class BedtimeTile : QuickTile() {
    override val label = R.string.tile_bedtime
    override val icon = R.drawable.sf_ic_moon
    override fun active(now: Long) = FamilyStore.state.value.bedtimeFrom in 1..now
    override fun toggle(now: Long) =
        FamilyActions.quick(if (active(now)) FamilyActions.Quick.BEDTIME_END else FamilyActions.Quick.BEDTIME_NOW, now)
}

class PlusFifteenTile : QuickTile() {
    override val label = R.string.tile_plus15
    override val icon = R.drawable.sf_ic_plus
    override fun active(now: Long): Boolean? = null
    override fun toggle(now: Long) = FamilyActions.quick(FamilyActions.Quick.PLUS_15, now)
}
