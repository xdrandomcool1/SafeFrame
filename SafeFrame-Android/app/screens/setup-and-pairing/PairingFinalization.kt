package com.childsafety.engine.ui.pairing

import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/**
 * Runs the post-`finish()` pairing commit even if addChild() flips `FamilySync.paired` and AppRoot
 * removes the pairing composable. The caller must still publish PROFILE/DONE only after this block.
 */
internal suspend fun runPairingFinalization(block: suspend () -> Unit) {
    withContext(NonCancellable) { block() }
}
