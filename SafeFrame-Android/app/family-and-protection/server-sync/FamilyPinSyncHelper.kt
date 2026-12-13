package com.childsafety.engine.sync

import android.content.Context
import com.childsafety.engine.core.crypto.WireCrypto
import com.childsafety.engine.core.sync.WireMessage
import com.childsafety.engine.security.ParentalSecurityManager
import org.json.JSONObject

/**
 * One parent PIN for the whole family (Android and iOS phones alike): after setting or changing
 * it, and right after pairing, this phone sends its PIN record (salt, hash, iterations, time;
 * never the PIN) end-to-end encrypted; receivers keep the newest.
 */
object PinSync {
    /**
     * Off the main thread: the Keystore and the network are involved. [newest] = pairing: this
     * phone's PIN becomes the family's even if the other phone set its own later.
     */
    fun send(context: Context, newest: Boolean = false) {
        val r = runCatching {
            ParentalSecurityManager(context.applicationContext).apply { if (newest) restamp() }.exportRecord()
        }.getOrNull() ?: return
        // 2.18.0: one PIN for the household, so every child's family gets it.
        FamilySync.sendToAll(
            WireMessage.PIN_UPDATE,
            JSONObject().put("salt", WireCrypto.b64u(r.salt)).put("hash", WireCrypto.b64u(r.hash))
                .put("iter", r.iterations).put("at", r.setAt)
        )
    }

    fun receive(context: Context, e: FamilyActions.Effect.PinUpdate) {
        runCatching {
            ParentalSecurityManager(context.applicationContext)
                .adopt(ParentalSecurityManager.PinRecord(e.salt, e.hash, e.iterations, e.setAt))
        }
    }
}
