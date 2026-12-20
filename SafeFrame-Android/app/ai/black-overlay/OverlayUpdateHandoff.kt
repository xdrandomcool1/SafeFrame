package com.childsafety.engine.overlay

import com.childsafety.engine.policy.ResolvedMaskRegion

/**
 * Mutable overlay payload reused by the frame lane and, separately, by the main thread. No payload
 * or lambda is allocated for an ordinary frame; the mask list itself remains owned by the caller.
 */
internal class OverlayUpdate {
    var masks: List<ResolvedMaskRegion> = emptyList()
    var fullScreen: Boolean = false
    var title: String? = null
    var subtitle: String? = null
    var instruction: String? = null
    var sceneCut: Boolean = false

    fun copyFrom(other: OverlayUpdate) {
        masks = other.masks
        fullScreen = other.fullScreen
        title = other.title
        subtitle = other.subtitle
        instruction = other.instruction
        sceneCut = other.sceneCut
    }

    fun clear() {
        masks = emptyList()
        fullScreen = false
        title = null
        subtitle = null
        instruction = null
        sceneCut = false
    }
}

/**
 * Generation-tagged, latest-only handoff between the capture lane and the main looper.
 *
 * A Handler message can already be dequeued when removeMessages() runs, so cancellation alone
 * cannot make a shared Runnable safe. Every post carries [generation]; clear/detach invalidates
 * that generation before posting its ordered cleanup barrier. A stale dequeued apply therefore
 * returns without touching a newer pending payload, and a stale cleanup cannot remove fresh plates.
 *
 * All methods are synchronized independently of the manager. The manager always acquires its own
 * monitor before these methods; the main-thread apply/cleanup paths never acquire the manager
 * monitor while holding this one, so there is no lock-order inversion.
 */
internal enum class OverlayBarrierKind { NONE, FULL, FULL_SCREEN }

/** A weaker full-screen dismiss never supersedes a pending full cleanup/detach or earlier dismiss. */
internal fun fullScreenDismissAllowed(kind: OverlayBarrierKind): Boolean =
    kind == OverlayBarrierKind.NONE

internal class OverlayUpdateHandoff {
    private var generation = 0L
    private var postedGeneration = 0L
    private var applyingGeneration = 0L
    private var updatePosted = false
    private var updateApplying = false
    private val pending = OverlayUpdate()

    // A full-screen dismiss seals the payload belonging to the already-queued apply. The original
    // message keeps its queue position; the dismiss and every newer offer use the next generation.
    private val sealed = OverlayUpdate()
    private var sealedGeneration = Long.MIN_VALUE
    private var sealedValid = false

    @Synchronized
    fun hasPendingOrApplying(): Boolean = updatePosted || updateApplying || sealedValid

    /**
     * Replaces the pending payload, preserving a scene cut from any earlier coalesced update.
     * Returns the generation to post, or null when the already-posted message will pick this up.
     */
    @Synchronized
    fun offer(update: OverlayUpdate): Long? {
        val accumulatedSceneCut = (updatePosted && pending.sceneCut) || update.sceneCut
        pending.copyFrom(update)
        pending.sceneCut = accumulatedSceneCut
        if (updatePosted) return null
        updatePosted = true
        postedGeneration = generation
        return generation
    }

    /**
     * Consumes [messageGeneration] into [out] only for the current posted generation or the original
     * apply sealed by a full-screen dismiss. Any other stale message changes nothing, including a
     * newer update's posted/applying flags.
     */
    @Synchronized
    fun beginApply(messageGeneration: Long, attached: Boolean, out: OverlayUpdate): Boolean {
        if (sealedValid && messageGeneration == sealedGeneration) {
            sealedValid = false
            if (!attached) {
                sealed.clear()
                return false
            }
            out.copyFrom(sealed)
            sealed.clear()
            updateApplying = true
            applyingGeneration = messageGeneration
            return true
        }
        if (messageGeneration != generation || !updatePosted || messageGeneration != postedGeneration) {
            return false
        }
        updatePosted = false
        if (!attached) {
            pending.clear()
            return false
        }
        out.copyFrom(pending)
        pending.clear()
        updateApplying = true
        applyingGeneration = messageGeneration
        return true
    }

    @Synchronized
    fun finishApply(messageGeneration: Long) {
        if (updateApplying && messageGeneration == applyingGeneration) {
            updateApplying = false
        }
    }

    /** A failed send has no dequeued message that could still consume the payload. */
    @Synchronized
    fun postFailed(messageGeneration: Long) {
        if (updatePosted && messageGeneration == generation && messageGeneration == postedGeneration) {
            updatePosted = false
            pending.clear()
        }
    }

    /** Invalidates queued and already-dequeued old messages; returns the cleanup generation. */
    @Synchronized
    fun invalidate(): Long {
        generation++
        updatePosted = false
        pending.clear()
        sealedValid = false
        sealed.clear()
        sealedGeneration = Long.MIN_VALUE
        return generation
    }

    /**
     * Seals the payload of an already-posted apply, then advances the generation for the dismiss
     * barrier and newer offers. The old apply keeps its queue position and consumes [sealed] once;
     * no delete/repost can move it behind an expiry callback. Clear/detach invalidates the seal too.
     */
    @Synchronized
    fun sealForFullScreenDismiss(): Long {
        if (updatePosted) {
            sealed.copyFrom(pending)
            sealedGeneration = generation
            sealedValid = true
            pending.clear()
            updatePosted = false
        }
        generation++
        return generation
    }

    @Synchronized
    fun isCleanupCurrent(messageGeneration: Long): Boolean = messageGeneration == generation
}
