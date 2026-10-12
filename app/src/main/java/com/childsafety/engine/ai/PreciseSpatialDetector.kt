package com.childsafety.engine.ai

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.RectF
import android.graphics.Paint
import com.childsafety.engine.logging.AppLogger
import com.childsafety.engine.policy.SafetyCategory
import java.nio.FloatBuffer
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

class PreciseSpatialDetector(
    private val context: Context,
    private val fallbackOnnxAssetPath: String = "models/nudenet_320n.onnx",
    val defaultConfidenceThreshold: Float = 0.35f
) {
    companion object {
        private const val MAX_DETECTIONS = 60
        private const val IOU_THRESHOLD = 0.45f
        private val SENSITIVE_CLASSES = intArrayOf(0, 2, 3, 4, 5, 6, 13, 14, 15, 16, 17)

        fun getPerClassThreshold(classId: Int): Float {
            return when (classId) {
                4, 14, 6 -> 0.30f
                3, 2 -> 0.32f
                0, 15 -> 0.35f
                16, 17 -> 0.38f
                5 -> 0.50f
                13 -> 0.55f
                else -> 0.35f
            }
        }

        private const val MODEL_RETRY_INTERVAL_MS = 30_000L
    }

    private var ortEnv: OrtEnvironment? = null
    private var ortSession: OrtSession? = null
    private var lastLoadAttemptMs = 0L

    private var currentModelW = 288
    private var currentModelH = 640
    private var onnxFloatBuffer: FloatBuffer = FloatBuffer.allocate(1 * 3 * 288 * 640)
    private val normLookup = FloatArray(256) { it * (1.0f / 255.0f) }
    private var pixelBuffer = IntArray(288 * 640)
    private var flatFloatArray = FloatArray(1 * 3 * 288 * 640)

    private var scaledBitmap = Bitmap.createBitmap(currentModelW, currentModelH, Bitmap.Config.ARGB_8888)
    private var scaledCanvas = Canvas(scaledBitmap)
    private val scaledPaint = Paint(Paint.FILTER_BITMAP_FLAG)

    init {
        tryLoadModels()
    }

    private fun tryLoadModels() {
        try {
            val env = OrtEnvironment.getEnvironment()
            val sessionOptions = OrtSession.SessionOptions().apply {
                setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
                setMemoryPatternOptimization(true)
                try {
                    addNnapi()
                    android.util.Log.i("SafetyEngine", "NNAPI Execution Provider successfully attached to ONNX FP32")
                } catch (e: Exception) {
                    android.util.Log.w("SafetyEngine", "NNAPI not available for ONNX FP32, falling back to CPU", e)
                }
                setIntraOpNumThreads(4)
                setInterOpNumThreads(1)
            }
            val modelBytes = context.assets.open(fallbackOnnxAssetPath).readBytes()
            ortSession = env.createSession(modelBytes, sessionOptions)
            ortEnv = env
            android.util.Log.i("SafetyEngine", "Loaded FP32 ONNX model successfully!")
        } catch (t: Throwable) {
            android.util.Log.e("SafetyEngine", "Failed to load FP32 ONNX model: ${t.message}", t)
        }
    }

    fun isModelLoaded(): Boolean = ortSession != null

    /**
     * Detects objects in the source bitmap.
     * Fail-closed: when inference or the model itself is unavailable, [SpatialDetectionResult.inferenceFailed]
     * is set so downstream policy can keep existing masks instead of treating the frame as safe.
     */
    @Synchronized
    fun detect(srcBitmap: Bitmap): SpatialDetectionResult {
        val startTime = System.nanoTime()
        val detections = mutableListOf<DetectedObject>()
        var inferenceFailed = false

        val srcW = srcBitmap.width
        val srcH = srcBitmap.height
        
        // Restored to 120k: 76.8k caused the AI to miss details on the Exynos A33.
        // 120k runs at ~160ms which is ~6 FPS, but retains much higher accuracy.
        val maxPixels = 120_000
        val aspect = srcW.toFloat() / srcH.toFloat()
        
        val targetH = (sqrt(maxPixels / aspect) / 32).roundToInt() * 32
        val targetW = (targetH * aspect / 32).roundToInt() * 32

        if (currentModelW != targetW || currentModelH != targetH || scaledBitmap.width != targetW || scaledBitmap.height != targetH) {
            currentModelW = targetW
            currentModelH = targetH
            
            val tensorElements = 1 * 3 * targetH * targetW
            if (onnxFloatBuffer.capacity() != tensorElements) {
                onnxFloatBuffer = FloatBuffer.allocate(tensorElements)
            }
            if (pixelBuffer.size != targetW * targetH) {
                pixelBuffer = IntArray(targetW * targetH)
            }
            if (flatFloatArray.size < tensorElements) {
                flatFloatArray = FloatArray(tensorElements)
            }
            
            if (!scaledBitmap.isRecycled) scaledBitmap.recycle()
            scaledBitmap = Bitmap.createBitmap(targetW, targetH, Bitmap.Config.ARGB_8888)
            scaledCanvas = Canvas(scaledBitmap)
        }

        scaledCanvas.drawBitmap(srcBitmap, null, RectF(0f, 0f, targetW.toFloat(), targetH.toFloat()), scaledPaint)
        scaledBitmap.getPixels(pixelBuffer, 0, targetW, 0, 0, targetW, targetH)

        val session = ortSession
        val env = ortEnv
        if (session == null || env == null) {
            // Model unavailable: do not report a silent "safe" frame. Retry loading in the
            // background so a transient load failure cannot leave the engine blind forever.
            inferenceFailed = true
            val now = System.currentTimeMillis()
            if (now - lastLoadAttemptMs > MODEL_RETRY_INTERVAL_MS) {
                lastLoadAttemptMs = now
                Thread { tryLoadModels() }.start()
            }
        } else {
            val totalPixels = targetW * targetH
            var rIdx = 0
            var gIdx = totalPixels
            var bIdx = totalPixels * 2

            for (i in 0 until totalPixels) {
                val px = pixelBuffer[i]
                flatFloatArray[rIdx++] = normLookup[(px shr 16) and 0xFF]
                flatFloatArray[gIdx++] = normLookup[(px shr 8) and 0xFF]
                flatFloatArray[bIdx++] = normLookup[px and 0xFF]
            }

            val totalElements = totalPixels * 3
            onnxFloatBuffer.position(0)
            onnxFloatBuffer.limit(totalElements)
            onnxFloatBuffer.put(flatFloatArray, 0, totalElements)
            onnxFloatBuffer.position(0)
            onnxFloatBuffer.limit(totalElements)

            val candidateDetections = mutableListOf<DetectedObject>()
            var inputTensor: OnnxTensor? = null
            try {
                inputTensor = OnnxTensor.createTensor(env, onnxFloatBuffer, longArrayOf(1, 3, targetH.toLong(), targetW.toLong()))
                val results = session.run(mapOf(session.inputNames.iterator().next() to inputTensor))

                try {
                    val rawOutput = results[0].value

                    if (rawOutput is Array<*> && rawOutput.isNotEmpty() && rawOutput[0] is Array<*>) {
                        @Suppress("UNCHECKED_CAST")
                        val matrix = rawOutput[0] as Array<FloatArray>
                        val numPredictions = matrix[0].size

                        val detectedFaces = mutableListOf<RectF>()

                        for (col in 0 until numPredictions) {
                            val femaleFace = matrix[4 + 1][col]
                            val maleFace = matrix[4 + 12][col]
                            val faceScore = max(femaleFace, maleFace)
                            if (faceScore >= 0.25f) {
                                val cx = matrix[0][col]
                                val cy = matrix[1][col]
                                val w = matrix[2][col]
                                val h = matrix[3][col]
                                val normalFace = RectF(
                                    ((cx - w / 2f) / targetW.toFloat()).coerceIn(0f, 1f),
                                    ((cy - h / 2f) / targetH.toFloat()).coerceIn(0f, 1f),
                                    ((cx + w / 2f) / targetW.toFloat()).coerceIn(0f, 1f),
                                    ((cy + h / 2f) / targetH.toFloat()).coerceIn(0f, 1f)
                                )
                                detectedFaces.add(normalFace)
                            }
                        }

                        for (col in 0 until numPredictions) {
                            var bestSensitiveScore = 0f
                            var bestSensitiveClassId = -1

                            for (cls in SENSITIVE_CLASSES) {
                                val score = matrix[4 + cls][col]
                                if (score > bestSensitiveScore) {
                                    bestSensitiveScore = score
                                    bestSensitiveClassId = cls
                                }
                            }

                            val classThreshold = getPerClassThreshold(bestSensitiveClassId)
                            if (bestSensitiveScore >= classThreshold && bestSensitiveClassId != -1) {
                                val cx = matrix[0][col]
                                val cy = matrix[1][col]
                                val w = matrix[2][col]
                                val h = matrix[3][col]

                                val normalRect = RectF(
                                    ((cx - w / 2f) / targetW.toFloat()).coerceIn(0f, 1f),
                                    ((cy - h / 2f) / targetH.toFloat()).coerceIn(0f, 1f),
                                    ((cx + w / 2f) / targetW.toFloat()).coerceIn(0f, 1f),
                                    ((cy + h / 2f) / targetH.toFloat()).coerceIn(0f, 1f)
                                )

                                val boxArea = normalRect.width() * normalRect.height()
                                if (boxArea < 0.00010f || normalRect.width() < 0.009f || normalRect.height() < 0.009f) continue

                                var isPortraitFalseAlarm = false
                                val candCenterX = normalRect.centerX()
                                val candCenterY = normalRect.centerY()

                                // High-confidence detections are never suppressed as portrait false
                                // alarms: a missed explicit region is worse than an extra mask.
                                for (face in detectedFaces) {
                                    if (bestSensitiveScore >= 0.55f) break
                                    if (calculateIoU(face, normalRect) > 0.12f) {
                                        isPortraitFalseAlarm = true
                                        break
                                    }
                                    val faceH = face.height()
                                    val neckBottom = face.bottom + faceH * 1.25f
                                    val neckLeft = face.left - face.width() * 0.35f
                                    val neckRight = face.right + face.width() * 0.35f
                                    if (candCenterX in neckLeft..neckRight && candCenterY in face.top..neckBottom) {
                                        if (bestSensitiveClassId in intArrayOf(5, 13) && bestSensitiveScore < 0.50f) {
                                            isPortraitFalseAlarm = true
                                            break
                                        }
                                    }
                                }

                                if (isPortraitFalseAlarm) continue

                                val category = mapNudeNetClassToCategory(bestSensitiveClassId)
                                if (category != null) {
                                    candidateDetections.add(DetectedObject(category, bestSensitiveScore, normalRect))
                                }
                            }
                        }
                    }
                } finally {
                    results.close()
                }
            } catch (t: Throwable) {
                // Fail-closed: signal the failure instead of returning an empty (safe-looking) result
                inferenceFailed = true
                AppLogger.e("SafetyEngine", "ONNX execution failed: ${t.message}", t)
            } finally {
                inputTensor?.close()
            }

            val filtered = applyNms(candidateDetections)
            detections.addAll(filtered)
            if (detections.isNotEmpty()) {
                AppLogger.i("SafetyEngine", "Valid AI Detections: ${detections.size}")
            }
        }

        val latencyMs = (System.nanoTime() - startTime) / 1_000_000
        return SpatialDetectionResult(detections, latencyMs, inferenceFailed)
    }

    private fun applyNms(candidates: List<DetectedObject>): List<DetectedObject> {
        if (candidates.isEmpty()) return emptyList()
        val sorted = candidates.sortedByDescending { it.confidence }
        val selected = mutableListOf<DetectedObject>()

        for (candidate in sorted) {
            var shouldSelect = true
            for (chosen in selected) {
                if (calculateIoU(chosen.boundingBox, candidate.boundingBox) > IOU_THRESHOLD) {
                    shouldSelect = false
                    break
                }
            }
            if (shouldSelect) {
                selected.add(candidate)
                if (selected.size >= MAX_DETECTIONS) break
            }
        }
        return selected
    }

    private fun calculateIoU(boxA: RectF, boxB: RectF): Float {
        val xA = max(boxA.left, boxB.left)
        val yA = max(boxA.top, boxB.top)
        val xB = min(boxA.right, boxB.right)
        val yB = min(boxA.bottom, boxB.bottom)

        val interArea = max(0f, xB - xA) * max(0f, yB - yA)
        val boxAArea = max(0f, boxA.right - boxA.left) * max(0f, boxA.bottom - boxA.top)
        val boxBArea = max(0f, boxB.right - boxB.left) * max(0f, boxB.bottom - boxB.top)
        val unionArea = boxAArea + boxBArea - interArea

        return if (unionArea <= 0f) 0f else interArea / unionArea
    }

    private fun mapNudeNetClassToCategory(classId: Int): SafetyCategory? {
        return when (classId) {
            0 -> SafetyCategory.EXPLICIT_SEXUAL
            1 -> null
            2 -> SafetyCategory.NUDITY
            3 -> SafetyCategory.NUDITY
            4 -> SafetyCategory.EXPLICIT_SEXUAL
            5 -> SafetyCategory.NUDITY
            6 -> SafetyCategory.EXPLICIT_SEXUAL
            7 -> null
            8 -> null
            9, 10 -> null
            11 -> null
            12 -> null
            13 -> SafetyCategory.NUDITY
            14 -> SafetyCategory.EXPLICIT_SEXUAL
            15 -> SafetyCategory.EXPLICIT_SEXUAL
            16 -> SafetyCategory.NUDITY
            17 -> SafetyCategory.NUDITY
            else -> null
        }
    }

    fun close() {
        ortSession?.close()
        ortSession = null
        ortEnv?.close()
        ortEnv = null
        if (!scaledBitmap.isRecycled) {
            scaledBitmap.recycle()
        }
    }
}
