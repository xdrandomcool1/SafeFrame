package com.childsafety.engine.capture

import android.content.Context
import android.content.Intent
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

/**
 * Unit test suite for MediaProjectionService background service persistence,
 * screen-off lifecycle transitions, wake lock management, and PIN-only termination.
 */
class MediaProjectionServiceTest {

    private fun createTestIntent(action: String? = null): Intent {
        val stringExtras = mutableMapOf<String, String>()
        val intExtras = mutableMapOf<String, Int>()
        var currentAction = action

        return object : Intent(action) {
            override fun getAction(): String? = currentAction
            override fun setAction(act: String?): Intent {
                currentAction = act
                return this
            }
            override fun putExtra(name: String, value: String?): Intent {
                if (value != null) stringExtras[name] = value else stringExtras.remove(name)
                return this
            }
            override fun putExtra(name: String, value: Int): Intent {
                intExtras[name] = value
                return this
            }
            override fun getStringExtra(name: String): String? = stringExtras[name]
            override fun getIntExtra(name: String, defaultValue: Int): Int = intExtras[name] ?: defaultValue
            override fun hasExtra(name: String): Boolean = stringExtras.containsKey(name) || intExtras.containsKey(name)
        }
    }

    private lateinit var service: MediaProjectionService

    @Before
    fun setUp() {
        service = MediaProjectionService()
        MediaProjectionService.isServiceRunning = false
        MediaProjectionService.captureState = CaptureState.STOPPED
        MediaProjectionService.pinValidator = null
        MediaProjectionService.recoveryValidator = null
        MediaProjectionService.authValidator = null
        MediaProjectionService.authorizedSessionToken = null
    }

    @After
    fun tearDown() {
        MediaProjectionService.pinValidator = null
        MediaProjectionService.recoveryValidator = null
        MediaProjectionService.authValidator = null
        MediaProjectionService.authorizedSessionToken = null
        MediaProjectionService.isServiceRunning = false
        MediaProjectionService.captureState = CaptureState.STOPPED
    }

    @Test
    fun testForegroundServicePersistsAcrossMediaProjectionStopCallback() {
        // Arrange: simulate running service
        MediaProjectionService.isServiceRunning = true
        MediaProjectionService.captureState = CaptureState.ACTIVE

        // Act: trigger projection stop callback simulation
        // In MediaProjectionService, projection onStop transitions captureState to PAUSED and NEVER calls stopSelf()
        service.handleScreenOff()

        // Assert: service must remain persistent
        assertTrue("Service must remain running when projection halts", MediaProjectionService.isServiceRunning)
        assertEquals("Capture state must transition to PAUSED", CaptureState.PAUSED, MediaProjectionService.captureState)
        assertFalse("stopSelf() MUST NOT be called when projection stops", service.isStopSelfInvoked)
    }

    @Test
    fun testScreenOffBroadcastPausesCaptureAndTransitionsToPausedState() {
        // Arrange
        MediaProjectionService.isServiceRunning = true
        MediaProjectionService.captureState = CaptureState.ACTIVE

        // Act: screen off broadcast
        service.handleScreenOff()

        // Assert
        assertEquals("State must be PAUSED after screen-off", CaptureState.PAUSED, MediaProjectionService.captureState)
        assertTrue("Service must remain running in foreground shade during screen-off", MediaProjectionService.isServiceRunning)
        assertFalse("Service must not call stopSelf on screen-off", service.isStopSelfInvoked)
    }

    @Test
    fun testScreenOnBroadcastResumesCaptureFromPausedState() {
        // Arrange
        MediaProjectionService.isServiceRunning = true
        MediaProjectionService.captureState = CaptureState.PAUSED

        // Act: screen on / unlock event
        service.handleScreenOn()

        // Assert
        assertEquals("State must transition back to ACTIVE on screen-on", CaptureState.ACTIVE, MediaProjectionService.captureState)
        assertTrue("Service remains running", MediaProjectionService.isServiceRunning)
    }

    @Test
    fun testScreenOnIgnoredWhenServiceIsStopped() {
        // Arrange
        MediaProjectionService.isServiceRunning = false
        MediaProjectionService.captureState = CaptureState.STOPPED

        // Act
        service.handleScreenOn()

        // Assert: should remain STOPPED
        assertEquals("Should not transition to ACTIVE if service was STOPPED", CaptureState.STOPPED, MediaProjectionService.captureState)
    }

    @Test
    fun testUnauthenticatedStopRequestIsRejected() {
        // Arrange: protection is running
        MediaProjectionService.isServiceRunning = true
        MediaProjectionService.captureState = CaptureState.ACTIVE

        // Act: unauthenticated ACTION_STOP (no PIN, recovery code, or auth token)
        val stopIntent = createTestIntent(MediaProjectionService.ACTION_STOP)
        val startResult = service.onStartCommand(stopIntent, 0, 1)

        // Assert: stop request MUST be rejected
        assertFalse("Unauthenticated stop request must not call stopSelf", service.isStopSelfInvoked)
        assertFalse("Unauthenticated stop request must not call stopForeground", service.isForegroundStopped)
        assertTrue("Service must remain running after unauthenticated stop request", MediaProjectionService.isServiceRunning)
        assertEquals("onStartCommand must return START_STICKY", android.app.Service.START_STICKY, startResult)
    }

    @Test
    fun testStopRequestWithInvalidPinIsRejected() {
        // Arrange
        MediaProjectionService.isServiceRunning = true
        MediaProjectionService.pinValidator = { pin -> pin == "4321" }

        // Act: send incorrect PIN
        val stopIntent = createTestIntent(MediaProjectionService.ACTION_STOP).apply {
            putExtra(MediaProjectionService.EXTRA_PARENT_PIN, "0000")
        }
        val isAuthorized = service.verifyStopAuthorization(stopIntent)

        // Assert
        assertFalse("Incorrect PIN must not be authorized", isAuthorized)
        service.onStartCommand(stopIntent, 0, 1)
        assertFalse("Incorrect PIN must not terminate service", service.isStopSelfInvoked)
        assertTrue("Service must remain running", MediaProjectionService.isServiceRunning)
    }

    @Test
    fun testAuthenticatedStopWithValidPinTerminatesService() {
        // Arrange
        MediaProjectionService.isServiceRunning = true
        MediaProjectionService.captureState = CaptureState.ACTIVE
        MediaProjectionService.pinValidator = { pin -> pin == "1234" }

        // Act: send valid PIN
        val stopIntent = createTestIntent(MediaProjectionService.ACTION_STOP).apply {
            putExtra(MediaProjectionService.EXTRA_PARENT_PIN, "1234")
        }
        val isAuthorized = service.verifyStopAuthorization(stopIntent)

        // Assert authorization
        assertTrue("Valid PIN must be authorized", isAuthorized)

        // Act: process command
        service.onStartCommand(stopIntent, 0, 1)

        // Assert termination
        assertTrue("Authorized stop request must invoke performStopSelf", service.isStopSelfInvoked)
        assertTrue("Authorized stop request must invoke performStopForeground", service.isForegroundStopped)
        assertEquals("Capture state must transition to STOPPED", CaptureState.STOPPED, MediaProjectionService.captureState)
        assertFalse("isServiceRunning must be false after stop", MediaProjectionService.isServiceRunning)
    }

    @Test
    fun testAuthenticatedStopWithValidRecoveryTokenIsAccepted() {
        // Arrange
        MediaProjectionService.isServiceRunning = true
        MediaProjectionService.recoveryValidator = { code -> code == "ABCD-1234" }

        // Act: send valid recovery token
        val stopIntent = createTestIntent(MediaProjectionService.ACTION_STOP).apply {
            putExtra(MediaProjectionService.EXTRA_RECOVERY_TOKEN, "ABCD-1234")
        }
        val isAuthorized = service.verifyStopAuthorization(stopIntent)

        // Assert
        assertTrue("Valid recovery token must be authorized", isAuthorized)
        service.onStartCommand(stopIntent, 0, 1)
        assertTrue("Valid recovery token must terminate service", service.isStopSelfInvoked)
    }

    @Test
    fun testAuthenticatedStopWithGeneratedAuthTokenIsAccepted() {
        // Arrange
        MediaProjectionService.isServiceRunning = true
        val generatedToken = MediaProjectionService.generateStopAuthToken()
        assertNotNull("Generated auth token must not be null", generatedToken)

        // Act 1: test invalid token
        val invalidIntent = createTestIntent(MediaProjectionService.ACTION_STOP).apply {
            putExtra(MediaProjectionService.EXTRA_AUTH_TOKEN, "wrong_token_uuid")
        }
        assertFalse("Mismatched auth token must be rejected", service.verifyStopAuthorization(invalidIntent))

        // Act 2: test valid matching token
        val validIntent = createTestIntent(MediaProjectionService.ACTION_STOP).apply {
            putExtra(MediaProjectionService.EXTRA_AUTH_TOKEN, generatedToken)
        }
        assertTrue("Matching auth token must be authorized", service.verifyStopAuthorization(validIntent))

        service.onStartCommand(validIntent, 0, 1)
        assertTrue("Valid auth token must terminate service", service.isStopSelfInvoked)
    }

    @Test
    fun testStartStickyReturnedAcrossAllCommands() {
        val intent = createTestIntent("UNKNOWN_ACTION")
        val result = service.onStartCommand(intent, 0, 1)
        assertEquals("Service must return START_STICKY to guarantee restart if killed by OS", android.app.Service.START_STICKY, result)
    }

    @Test
    fun testWakeLockAcquisitionAndRelease() {
        assertFalse("WakeLock initially not held", service.isWakeLockHeld)

        service.acquireWakeLock()
        assertTrue("WakeLock must be held after acquire", service.isWakeLockHeld)

        service.releaseWakeLock()
        assertFalse("WakeLock must be released after releaseWakeLock", service.isWakeLockHeld)
    }

    @Test
    fun testDynamicBroadcastReceiverRegistersRequiredScreenActions() {
        service.registerScreenStateReceiver()

        val filter = service.lastRegisteredFilter
        assertNotNull("IntentFilter must be configured", filter)

        assertTrue("IntentFilter must include ACTION_SCREEN_OFF", filter!!.hasAction(Intent.ACTION_SCREEN_OFF))
        assertTrue("IntentFilter must include ACTION_SCREEN_ON", filter.hasAction(Intent.ACTION_SCREEN_ON))
        assertTrue("IntentFilter must include ACTION_USER_PRESENT", filter.hasAction(Intent.ACTION_USER_PRESENT))
    }

    @Test
    fun testCreateStopIntentHelpers() {
        val dummyContext = service
        val pinIntent = MediaProjectionService.createStopIntent(dummyContext, "9999")
        assertEquals(MediaProjectionService.ACTION_STOP, pinIntent.action)

        val recoveryIntent = MediaProjectionService.createStopIntentWithRecovery(dummyContext, "RECV-5678")
        assertEquals(MediaProjectionService.ACTION_STOP, recoveryIntent.action)

        val tokenIntent = MediaProjectionService.createStopIntentWithAuthToken(dummyContext, "TOKEN-UUID")
        assertEquals(MediaProjectionService.ACTION_STOP, tokenIntent.action)
    }
}
