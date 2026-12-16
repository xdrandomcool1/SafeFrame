package com.childsafety.engine.nativebridge

import java.nio.ByteBuffer
import java.nio.FloatBuffer

/**
 * JNI bridge to the Rust native engine (`libsafeframe_native.so` on Android,
 * `safeframe_native.dll` / `.so` / `.dylib` on JVM tests).
 *
 * Every caller keeps a safe Kotlin fallback when [isAvailable] is false (or when
 * [bypassForBenchmark] is set by parity/speed benchmarks, or 3.6.1 when the crash breaker
 * switched the engine off, [disabledByCrashBreaker]).
 */
object SafeFrameNative {
    @Volatile
    var isAvailable: Boolean = false
        private set

    /** Test/benchmark hook: when true, callers take the original Kotlin path for A/B timing. */
    @Volatile
    var bypassForBenchmark: Boolean = false

    /**
     * 3.6.1: set by the app's crash breaker ([NativeCrashBreaker]) after repeated native crashes;
     * every caller then takes its Kotlin fallback for the rest of this process. Never set back to
     * false at runtime (handle-based objects such as the change detector must not switch paths
     * mid-life); the next process decides again.
     */
    @Volatile
    var disabledByCrashBreaker: Boolean = false
        private set

    /** Switches the native engine off for this process (see [disabledByCrashBreaker]). */
    fun disableByCrashBreaker() {
        disabledByCrashBreaker = true
    }

    val enabled: Boolean
        get() = isAvailable && !bypassForBenchmark && !disabledByCrashBreaker

    init {
        isAvailable = try {
            System.loadLibrary("safeframe_native")
            nativeVersion() == 1
        } catch (_: Throwable) {
            false
        }
    }

    @JvmStatic
    external fun nativeVersion(): Int

    // --- Capture & Tensor Packing ---

    @JvmStatic
    external fun nativeUnpackRgbaToBitmap(
        srcPlane: ByteBuffer,
        srcStride: Int,
        pixelStride: Int,
        width: Int,
        height: Int,
        dstBitmap: Any
    ): Boolean

    @JvmStatic
    external fun nativeFillPadding(inputFloatBuf: FloatBuffer, size: Int): Boolean

    @JvmStatic
    external fun nativePackArgbToChw(
        pixels: IntArray,
        dw: Int,
        dh: Int,
        padX: Int,
        padY: Int,
        size: Int,
        inputFloatBuf: FloatBuffer
    ): Boolean

    @JvmStatic
    external fun nativePackBitmapTile(
        laneIndex: Int,
        srcBitmap: Any,
        rx0: Int,
        ry0: Int,
        rw: Int,
        rh: Int,
        dw: Int,
        dh: Int,
        padX: Int,
        padY: Int,
        size: Int,
        inputFloatBuf: FloatBuffer
    ): Boolean

    // --- YOLOv8 Decode + Skin / Edge / NMS / MaskMerge / UnionCoverage ---

    @JvmStatic
    external fun nativeCollectLane(
        laneIndex: Int,
        outputFloatBuf: FloatBuffer,
        pixelsOrNull: IntArray?,
        dw: Int,
        dh: Int,
        padX: Int,
        padY: Int,
        offX: Float,
        offY: Float,
        spanX: Float,
        spanY: Float,
        regionW: Float,
        regionH: Float,
        admitLow: Boolean,
        skinRule: Int,
        outScore: FloatArray,
        outL: FloatArray,
        outT: FloatArray,
        outR: FloatArray,
        outB: FloatArray,
        outCls: IntArray,
        outPart: IntArray,
        outSkin: FloatArray,
        outHaloTop: FloatArray,
        outHaloBottom: FloatArray,
        outHaloSide: FloatArray,
        outSpread: FloatArray,
        outEdge: FloatArray,
        outFaceL: FloatArray,
        outFaceT: FloatArray,
        outFaceR: FloatArray,
        outFaceB: FloatArray,
        outCounts: IntArray
    ): Boolean

    @JvmStatic
    external fun nativeSkinRatioFor(
        rule: Int,
        pixels: IntArray,
        stride: Int,
        x0: Int,
        y0: Int,
        x1: Int,
        y1: Int
    ): Float

    @JvmStatic
    external fun nativeSkinSpread(
        pixels: IntArray,
        stride: Int,
        x0: Int,
        y0: Int,
        x1: Int,
        y1: Int
    ): Float

    @JvmStatic
    external fun nativeSkinHaloFor(
        rule: Int,
        pixels: IntArray,
        imgW: Int,
        imgH: Int,
        x0: Int,
        y0: Int,
        x1: Int,
        y1: Int,
        outHalo: FloatArray
    ): Boolean

    @JvmStatic
    external fun nativeEdgeDensity(
        pixels: IntArray,
        stride: Int,
        x0: Int,
        y0: Int,
        x1: Int,
        y1: Int
    ): Float

    @JvmStatic
    external fun nativeGreedyNms(
        score: FloatArray,
        l: FloatArray,
        t: FloatArray,
        r: FloatArray,
        b: FloatArray,
        count: Int,
        iouThreshold: Float,
        order: IntArray,
        keepOut: IntArray,
        maxKeep: Int,
        groupOrNull: IntArray?
    ): Int

    @JvmStatic
    external fun nativeMaskMergeGroups(
        quads: FloatArray,
        count: Int,
        maxRegions: Int,
        gapPx: Int,
        screenArea: Int
    ): IntArray?

    @JvmStatic
    external fun nativeUnionCoverage(
        rects: IntArray,
        count: Int,
        screenW: Int,
        screenH: Int
    ): Float

    // --- Tier 0 ChangeDetector + Bitmap Samplers ---

    @JvmStatic
    external fun nativeChangeCreate(
        lowResW: Int,
        lowResH: Int,
        changeThreshold: Float,
        skipThreshold: Float
    ): Long

    @JvmStatic
    external fun nativeChangeDestroy(handle: Long)

    @JvmStatic
    external fun nativeChangeSetExempt(handle: Long, regionsOrNull: FloatArray?, nowMs: Long)

    @JvmStatic
    external fun nativeChangeEvalPixels(
        handle: Long,
        pixels: IntArray,
        nowMs: Long,
        outFloats: FloatArray,
        outInts: IntArray,
        outLongs: LongArray
    ): Boolean

    @JvmStatic
    external fun nativeChangeEvalBitmap(
        handle: Long,
        bitmap: Any,
        nowMs: Long,
        outFloats: FloatArray,
        outInts: IntArray,
        outLongs: LongArray
    ): Boolean

    @JvmStatic
    external fun nativeChangeMarkAnalysed(handle: Long, lane: Int)

    @JvmStatic
    external fun nativeChangeInvalidateLanes(handle: Long)

    @JvmStatic
    external fun nativeChangeChangedSince(
        handle: Long,
        lane: Int,
        l: Float,
        t: Float,
        r: Float,
        b: Float
    ): Boolean

    @JvmStatic
    external fun nativeChangeReset(handle: Long)

    @JvmStatic
    external fun nativeBlackShareBitmap(
        bitmap: Any,
        left: Float,
        top: Float,
        right: Float,
        bottom: Float
    ): Float

    @JvmStatic
    external fun nativeRingSignatureBitmap(
        bitmap: Any,
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
        regions: FloatArray,
        outRing: IntArray
    ): Int

    // --- Crypto (WireCrypto & FamilyBackup) ---

    @JvmStatic
    external fun nativeSha256(data: ByteArray): ByteArray?

    @JvmStatic
    external fun nativeEd25519Public(seed: ByteArray): ByteArray?

    @JvmStatic
    external fun nativeEd25519Sign(seed: ByteArray, message: ByteArray): ByteArray?

    @JvmStatic
    external fun nativeEd25519Verify(publicKey: ByteArray, message: ByteArray, signature: ByteArray): Boolean

    @JvmStatic
    external fun nativeX25519Public(privateKey: ByteArray): ByteArray?

    @JvmStatic
    external fun nativeX25519Shared(privateKey: ByteArray, peerPublic: ByteArray): ByteArray?

    @JvmStatic
    external fun nativeAeadSeal(
        key: ByteArray,
        nonce: ByteArray,
        aad: ByteArray,
        plaintext: ByteArray
    ): ByteArray?

    @JvmStatic
    external fun nativeAeadOpen(
        key: ByteArray,
        nonce: ByteArray,
        aad: ByteArray,
        ciphertext: ByteArray
    ): ByteArray?

    @JvmStatic
    external fun nativeHkdfSha256(
        ikm: ByteArray,
        salt: ByteArray,
        info: ByteArray,
        length: Int
    ): ByteArray?

    @JvmStatic
    external fun nativePbkdf2HmacSha256(
        password: ByteArray,
        salt: ByteArray,
        iterations: Int,
        keyLen: Int
    ): ByteArray?

    // --- Offline Text Risk Classifier & Normalizer ---

    @JvmStatic
    external fun nativeTextFoldAccents(text: String): String?

    @JvmStatic
    external fun nativeTextNormalize(text: String): String?

    @JvmStatic
    external fun nativeTextClassifyDefault(text: String, outInts: IntArray): Boolean

    // --- Keyboard Math ---

    /** 3.6.0: false = nothing was written (bad sizes, JNI error); the caller resamples in Kotlin. */
    @JvmStatic
    external fun nativeGlideResample(
        xs: FloatArray,
        ys: FloatArray,
        n: Int,
        ox: FloatArray,
        oy: FloatArray
    ): Boolean

    @JvmStatic
    external fun nativeGlideWordCost(
        px: FloatArray,
        py: FloatArray,
        m: Int,
        ux: FloatArray,
        uy: FloatArray,
        pathLen: Float,
        keyWidth: Float
    ): Double

    @JvmStatic
    external fun nativeOsaDistance(
        a: ByteArray,
        b: ByteArray,
        proxMask: IntArray,
        limit: Double
    ): Double

    // --- DNS Packet ---

    @JvmStatic
    external fun nativeDnsChecksum(buf: ByteArray, off: Int, len: Int): Int

    @JvmStatic
    external fun nativeDnsParseUdp(packet: ByteArray, length: Int, outFields: IntArray): Boolean

    @JvmStatic
    external fun nativeDnsBuildUdp(
        out: ByteArray,
        srcIp: Int,
        srcPort: Int,
        dstIp: Int,
        dstPort: Int,
        payload: ByteArray,
        payloadLen: Int,
        id: Int
    ): Int
}
