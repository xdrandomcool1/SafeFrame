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

/**
 * 2.10.1: "SOS" on the child's phone. A Quick Settings tile is one swipe and one tap away from any
 * screen, which is what makes it worth having, but that is also how an accidental SOS happens: so
 * the first tap only arms it ("Koppints újra"), and the second tap within [ARM_MS] sends it.
 *
 * The tap carries the same meaning as the row on the child's "Ma" screen: [SosSender] records the
 * HIGH signal, attaches the freshest position the phone already has and syncs at once. On a parent
 * phone the tile stays unavailable, so it cannot raise an SOS as the child.
 */
class SosTile : TileService() {
    private var armedAt = 0L

    override fun onStartListening() {
        super.onStartListening()
        // A tile reopened after the window closes starts disarmed, not half-armed.
        if (System.currentTimeMillis() - armedAt >= ARM_MS) armedAt = 0L
        render()
    }

    override fun onClick() {
        super.onClick()
        if (!usable()) return
        val now = System.currentTimeMillis()
        if (armedAt != 0L && now - armedAt < ARM_MS) {
            armedAt = 0L
            // Off the main thread: the first send opens the Keystore. The tile says "Úton van…"
            // (not "Elküldve"): the envelope is queued in the outbox and a tile cannot know
            // whether the relay has acked it yet — claiming delivery here would be dishonest
            // when the phone is offline (4.0.8).
            val app = applicationContext
            Thread({ com.childsafety.engine.sync.SosSender.send(app) }, "SafeFrame-Sos").start()
            render(sent = true)
        } else {
            armedAt = now
            render(armed = true)
        }
    }

    private fun usable(): Boolean {
        FamilyStore.init(applicationContext)
        FamilySync.init(applicationContext)
        return FamilyStore.state.value.role == DeviceRole.CHILD && FamilySync.isPaired
    }

    private fun render(armed: Boolean = false, sent: Boolean = false) {
        val tile = qsTile ?: return
        tile.label = getString(R.string.sos101_tile)
        tile.icon = Icon.createWithResource(this, R.drawable.sf_ic_phone)
        tile.state = when {
            !usable() -> Tile.STATE_UNAVAILABLE
            armed -> Tile.STATE_ACTIVE
            else -> Tile.STATE_INACTIVE
        }
        if (Build.VERSION.SDK_INT >= 29) tile.subtitle = when {
            !usable() -> getString(R.string.tile_unpaired)
            sent -> getString(R.string.sos101_tile_queued)
            armed -> getString(R.string.sos101_tile_armed)
            else -> null
        }
        tile.updateTile()
    }

    companion object {
        private const val ARM_MS = 5_000L
    }
}
