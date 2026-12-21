package com.childsafety.engine

import com.childsafety.engine.ui.pairing.runPairingFinalization
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test

/** Regression: paired-state recomposition must not cancel PIN/limits finalization halfway. */
class PairingFinalizationTest {

    @Test fun finalizationSurvivesCallerCancellation() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val finished = CompletableDeferred<Unit>()
        val job = launch {
            runPairingFinalization {
                started.complete(Unit)
                delay(40)
                finished.complete(Unit)
            }
        }
        started.await()
        job.cancel() // the composable/LaunchedEffect is removed after FamilySync.paired changes
        finished.await()
        job.join()
        assertTrue("the commit finished after its caller was cancelled", finished.isCompleted)
    }
}
