package com.childsafety.engine.ai

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import com.childsafety.engine.logging.AppLogger
import com.childsafety.engine.policy.SafetyCategory
import org.tensorflow.lite.Interpreter
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.channels.FileChannel
import kotlin.math.max
import kotlin.math.min

/**
 * Tier 2: Real-World Spatial Object & Safety Detector.
 * Executes genuine pre-trained neural networks (NudeNet YOLOv8-320 ONNX)
 * with TFLite fallback for real-time edge bounding box detection.
 */
class PreciseSpatialDetector(
    private val context: Context,
    private val onnxModelAssetPath: String = "models/nudenet_320n_int8.onnx",
    private val fallbackOnnxAssetPath: String = "models/nudenet_320n.onnx",
    private val tfliteModelAssetPath: String = "models/precise_spatial_detector_int8.tflite",
    val defaultConfidenceThreshold: Float = 0.35f
) {
    companion object {
        const val FAST_PORTRAIT_W = 320
        const val FAST_PORTRAIT_H = 704
        const val DEEP_PORTRAIT_W = 480
        const val DEEP_PORTRAIT_H = 1056
        private const val MAX_DETECTIONS = 60
        private const val IOU_THRESHOLD = 0.45f

        // Sensitive classes from NudeNet 18-class taxonomy:
        // 0: FEMALE_GENITALIA_COVERED, 2: BUTTOCKS_EXPOSED, 3: FEMALE_BREAST_EXPOSED,
        // 4: FEMALE_GENITALIA_EXPOSED, 5: MALE_BREAST_EXPOSED, 6: ANUS_EXPOSED,
        // 13: BELLY_EXPOSED, 14: MALE_GENITALIA_EXPOSED, 15: ANUS_COVERED,
        // 16: FEMALE_BREAST_COVERED, 17: BUTTOCKS_COVERED
        private val SENSITIVE_CLASSES = intArrayOf(0, 2, 3, 4, 5, 6, 13, 14, 15, 16, 17)

        fun getPerClassThreshold(classId: Int): Float {
            return when (classId) {
                // High severity explicit content (genitalia exposed, anus exposed)
                4, 14, 6 -> 0.18f
                // Exposed female breasts, exposed buttocks
                3, 2 -> 0.20f
                // Covered genitalia, covered anus (bikini bottom, lingerie, panties)
                0, 15 -> 0.22f
                // Covered female breasts, covered buttocks (bikini top, bra, underwear)
                16, 17 -> 0.22f
                // Exposed belly/midriff (bikini stomach vs normal gap)
                13 -> 0.35f
                // Male breast exposed (shirtless man)
                5 -> 0.42f
                else -> 0.22f
            }
        }
    }

    private var ortEnv: OrtEnvironment? = null
    private var ortSession: OrtSession? = null

    private var interpreter: Interpreter? = null
    private var inputSize = 320
    private var maxDetections = MAX_DETECTIONS

    private var currentModelW = FAST_PORTRAIT_W
    private var currentModelH = FAST_PORTRAIT_H
    private val maxPixels = DEEP_PORTRAIT_W * DEEP_PORTRAIT_H // 506,880 pixels

    // Float buffer for ONNX (NCHW 1x3xHxW)
    private var onnxFloatBuffer: FloatBuffer = FloatBuffer.allocate(1 * 3 * maxPixels)
    // Precomputed normalization lookup table (replaces float divisions per frame)
    private val normLookup = FloatArray(256) { it * (1.0f / 255.0f) }
    private var pixelBuffer = IntArray(maxPixels)
    // Flat primitive float array for single bulk SIMD JNI buffer transfer
    private val flatFloatArray = FloatArray(1 * 3 * maxPixels)

    // TFLite buffers
    private var inputBuffer: ByteBuffer = ByteBuffer.allocateDirect(1 * 320 * 320 * 3).apply {
        order(ByteOrder.nativeOrder())
    }
    private var outputBoxes = Array(1) { Array(MAX_DETECTIONS) { FloatArray(4) } }
    private var outputClasses = Array(1) { FloatArray(MAX_DETECTIONS) }
    private var outputScores = Array(1) { FloatArray(MAX_DETECTIONS) }
    private var outputCount = FloatArray(1)

    // Preallocated Bitmaps & Canvases for Fast & Deep portrait modes (Zero runtime heap churn & GC)
    private val fastBitmap = Bitmap.createBitmap(FAST_PORTRAIT_W, FAST_PORTRAIT_H, Bitmap.Config.ARGB_8888)
    private val fastCanvas = Canvas(fastBitmap)
    private val deepBitmap = Bitmap.createBitmap(DEEP_PORTRAIT_W, DEEP_PORTRAIT_H, Bitmap.Config.ARGB_8888)
    private val deepCanvas = Canvas(deepBitmap)
    private var dynamicBitmap: Bitmap? = null
    private var dynamicCanvas: Canvas? = null
    private val scaledPaint = Paint(Paint.FILTER_BITMAP_FLAG)

    init {
        tryLoadModels()
    }

    private fun tryLoadModels() {
        var loaded = false
        // 1. Try loading energy-efficient INT8 quantized ONNX model
        try {
            val env = OrtEnvironment.getEnvironment()
            val sessionOptions = OrtSession.SessionOptions().apply {
                setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
                setIntraOpNumThreads(2) // 2 threads: optimal for mobile big cores without thermal throttling
                setInterOpNumThreads(1)
                try {
                    addNnapi()
                } catch (t: Throwable) {
                    // NNAPI optional
                }
            }
            val modelBytes = context.assets.open(onnxModelAssetPath).readBytes()
            ortSession = env.createSession(modelBytes, sessionOptions)
            ortEnv = env
            loaded = true
            android.util.Log.i("SafetyEngine", "Loaded INT8 ONNX model successfully!")
        } catch (t: Throwable) {
            android.util.Log.w("SafetyEngine", "INT8 model load failed (${t.message}), falling back to FP32 ONNX model")
        }

        // 2. Fallback to standard FP32 ONNX model if INT8 has unsupported ops on this runtime
        if (!loaded) {
            try {
                val env = OrtEnvironment.getEnvironment()
                val sessionOptions = OrtSession.SessionOptions().apply {
                    setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
                    setIntraOpNumThreads(2)
                    setInterOpNumThreads(1)
                }
                val modelBytes = context.assets.open(fallbackOnnxAssetPath).readBytes()
                ortSession = env.createSession(modelBytes, sessionOptions)
                ortEnv = env
                loaded = true
                android.util.Log.i("SafetyEngine", "Loaded FP32 ONNX model successfully! Inputs: ${ortSession?.inputNames}, Outputs: ${ortSession?.outputNames}")
            } catch (t: Throwable) {
                android.util.Log.e("SafetyEngine", "Failed to load FP32 ONNX model: ${t.message}", t)
                ortSession = null
                ortEnv = null
            }
        }

        // 3. Load TFLite model ONLY as last resort fallback if ONNX failed to load
        if (!loaded) {
            try {
                val assetFileDescriptor = context.assets.openFd(tfliteModelAssetPath)
                val inputStream = FileInputStream(assetFileDescriptor.fileDescriptor)
                val fileChannel = inputStream.channel
                val startOffset = assetFileDescriptor.startOffset
                val declaredLength = assetFileDescriptor.declaredLength
                val modelBuffer = fileChannel.map(FileChannel.MapMode.READ_ONLY, startOffset, declaredLength)

                val options = Interpreter.Options().apply {
                    setNumThreads(2)
                    setUseNNAPI(false)
                }
                val interp = Interpreter(modelBuffer, options)
                val inShape = interp.getInputTensor(0).shape()
                val outBoxesShape = interp.getOutputTensor(0).shape()

                inputSize = inShape.getOrNull(1) ?: 320
                maxDetections = outBoxesShape.getOrNull(1) ?: MAX_DETECTIONS

                inputBuffer = ByteBuffer.allocateDirect(1 * inputSize * inputSize * 3).apply {
                    order(ByteOrder.nativeOrder())
                }
                outputBoxes = Array(1) { Array(maxDetections) { FloatArray(4) } }
                outputClasses = Array(1) { FloatArray(maxDetections) }
                outputScores = Array(1) { FloatArray(maxDetections) }
                outputCount = FloatArray(1)

                interpreter = interp
            } catch (e: Exception) {
                interpreter = null
            }
        }
    }

    fun isModelLoaded(): Boolean = ortSession != null || interpreter != null

    @Synchronized
    fun detect(srcBitmap: Bitmap, isDeepScan: Boolean = false): Pair<List<DetectedObject>, Long> {
        val startTime = System.nanoTime()
        val detections = mutableListOf<DetectedObject>()

        // 1. Direct aspect-ratio matched scaling (Zero black bars, maximum detail capture)
        val srcW = srcBitmap.width
        val srcH = srcBitmap.height
        val isPortrait = srcH >= srcW

        val baseW = if (isDeepScan) DEEP_PORTRAIT_W else FAST_PORTRAIT_W
        val baseH = if (isDeepScan) DEEP_PORTRAIT_H else FAST_PORTRAIT_H

        val targetW = if (isPortrait) baseW else baseH
        val targetH = if (isPortrait) baseH else baseW

        val activeBitmap: Bitmap
        val activeCanvas: Canvas

        if (targetW == FAST_PORTRAIT_W && targetH == FAST_PORTRAIT_H) {
            activeBitmap = fastBitmap
            activeCanvas = fastCanvas
        } else if (targetW == DEEP_PORTRAIT_W && targetH == DEEP_PORTRAIT_H) {
            activeBitmap = deepBitmap
            activeCanvas = deepCanvas
        } else {
            // Rare landscape or non-standard aspect ratio fallback
            if (dynamicBitmap == null || dynamicBitmap!!.width != targetW || dynamicBitmap!!.height != targetH) {
                dynamicBitmap?.recycle()
                dynamicBitmap = Bitmap.createBitmap(targetW, targetH, Bitmap.Config.ARGB_8888)
                dynamicCanvas = Canvas(dynamicBitmap!!)
            }
            activeBitmap = dynamicBitmap!!
            activeCanvas = dynamicCanvas!!
        }

        activeCanvas.drawBitmap(srcBitmap, null, Rect(0, 0, targetW, targetH), scaledPaint)

        // 2. Execute ONNX Runtime if available (Genuine NudeNet INT8 model)
        val session = ortSession
        val env = ortEnv
        if (session != null && env != null) {
            activeBitmap.getPixels(pixelBuffer, 0, targetW, 0, 0, targetW, targetH)

            // Fill float buffer in NCHW format: [1, 3, targetH, targetW] in a SINGLE cache-friendly loop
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

            // High-speed SIMD bulk memory transfer into ONNX float buffer
            onnxFloatBuffer.rewind()
            onnxFloatBuffer.put(flatFloatArray, 0, totalPixels * 3)
            onnxFloatBuffer.rewind()

            val inputTensor = OnnxTensor.createTensor(env, onnxFloatBuffer, longArrayOf(1, 3, targetH.toLong(), targetW.toLong()))
            val results = session.run(mapOf(session.inputNames.first() to inputTensor))
            val candidateDetections = mutableListOf<DetectedObject>()

            try {
                val rawOutput = results[0].value

                // YOLOv8 output format is [1, 22, N]
                if (rawOutput is Array<*> && rawOutput.isNotEmpty() && rawOutput[0] is Array<*>) {
                    @Suppress("UNCHECKED_CAST")
                    val matrix = rawOutput[0] as Array<FloatArray> // [22, N]
                    val numPredictions = matrix[0].size

                    var globalMaxScore = 0f
                    var globalMaxClass = -1

                    // 1. Pass: Detect all faces across the image for portrait/talking-head protection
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
                            val x1 = (cx - w / 2f) / targetW.toFloat()
                            val y1 = (cy - h / 2f) / targetH.toFloat()
                            val x2 = (cx + w / 2f) / targetW.toFloat()
                            val y2 = (cy + h / 2f) / targetH.toFloat()
                            detectedFaces.add(RectF(
                                x1.coerceIn(0f, 1f),
                                y1.coerceIn(0f, 1f),
                                x2.coerceIn(0f, 1f),
                                y2.coerceIn(0f, 1f)
                            ))
                        }
                    }

                    // 2. Pass: Evaluate sensitive threats against tuned per-class thresholds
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

                        if (bestSensitiveScore > globalMaxScore) {
                            globalMaxScore = bestSensitiveScore
                            globalMaxClass = bestSensitiveClassId
                        }

                        val classThreshold = getPerClassThreshold(bestSensitiveClassId)
                        if (bestSensitiveScore >= classThreshold && bestSensitiveClassId != -1) {
                            val cx = matrix[0][col]
                            val cy = matrix[1][col]
                            val w = matrix[2][col]
                            val h = matrix[3][col]

                            val x1 = (cx - w / 2f) / targetW.toFloat()
                            val y1 = (cy - h / 2f) / targetH.toFloat()
                            val x2 = (cx + w / 2f) / targetW.toFloat()
                            val y2 = (cy + h / 2f) / targetH.toFloat()

                            val normalRect = RectF(
                                x1.coerceIn(0f, 1f),
                                y1.coerceIn(0f, 1f),
                                x2.coerceIn(0f, 1f),
                                y2.coerceIn(0f, 1f)
                            )

                            // A. Noise rejection: only reject sub-pixel noise, preserve real thumbnail detections
                            val boxArea = normalRect.width() * normalRect.height()
                            if (boxArea < 0.00010f || normalRect.width() < 0.009f || normalRect.height() < 0.009f) {
                                continue
                            }

                            // B. Portrait face & neck suppression: prevents false positives on talking heads / necks
                            var isPortraitFalseAlarm = false
                            val candCenterX = normalRect.centerX()
                            val candCenterY = normalRect.centerY()

                            for (face in detectedFaces) {
                                // Overlap with face bounding box
                                if (calculateIoU(face, normalRect) > 0.12f) {
                                    isPortraitFalseAlarm = true
                                    break
                                }
                                // Neck / chin / collar zone directly beneath detected face
                                val faceH = face.height()
                                val neckBottom = face.bottom + faceH * 1.25f
                                val neckLeft = face.left - face.width() * 0.35f
                                val neckRight = face.right + face.width() * 0.35f
                                if (candCenterX in neckLeft..neckRight && candCenterY in face.top..neckBottom) {
                                    // Only suppress male breast or belly with low confidence in immediate collar zone
                                    if (bestSensitiveClassId in intArrayOf(5, 13) && bestSensitiveScore < 0.50f) {
                                        isPortraitFalseAlarm = true
                                        break
                                    }
                                }
                            }

                            if (isPortraitFalseAlarm) {
                                continue
                            }

                            val category = mapNudeNetClassToCategory(bestSensitiveClassId)
                            if (category != null) {
                                candidateDetections.add(DetectedObject(category, bestSensitiveScore, normalRect))
                            }
                        }
                    }
                    AppLogger.d("SafetyEngine", "Frame evaluated: globalMaxScore=${(globalMaxScore * 100).toInt()}% class=$globalMaxClass, candidates=${candidateDetections.size}")
                }
            } finally {
                inputTensor.close()
                results.close()
            }

            // Non-Maximum Suppression (NMS)
            val filtered = applyNms(candidateDetections)
            detections.addAll(filtered)
            if (detections.isNotEmpty()) {
                AppLogger.i("SafetyEngine", "Valid AI Detections: ${detections.size} -> ${detections.map { "${it.category.name}(${(it.confidence * 100).toInt()}%) at ${it.boundingBox}" }}")
            }
        } else {
            // Fallback to TFLite interpreter
            val activeInterpreter = interpreter
            if (activeInterpreter != null) {
                inputBuffer.rewind()
                val tfliteBitmap = Bitmap.createScaledBitmap(srcBitmap, inputSize, inputSize, true)
                val pixels = IntArray(inputSize * inputSize)
                tfliteBitmap.getPixels(pixels, 0, inputSize, 0, 0, inputSize, inputSize)
                tfliteBitmap.recycle()

                for (pixel in pixels) {
                    inputBuffer.put(((pixel shr 16) and 0xFF).toByte())
                    inputBuffer.put(((pixel shr 8) and 0xFF).toByte())
                    inputBuffer.put((pixel and 0xFF).toByte())
                }

                val outputsMap = mapOf(
                    0 to outputBoxes,
                    1 to outputClasses,
                    2 to outputScores,
                    3 to outputCount
                )
                activeInterpreter.runForMultipleInputsOutputs(arrayOf(inputBuffer), outputsMap)

                val count = outputCount[0].toInt().coerceIn(0, maxDetections)
                for (i in 0 until count) {
                    val score = outputScores[0][i]
                    if (score >= defaultConfidenceThreshold) {
                        val classId = outputClasses[0][i].toInt()
                        val category = SafetyCategory.fromModelIndex(classId)
                        val rawBox = outputBoxes[0][i]

                        val letterboxedRect = RectF(rawBox[1], rawBox[0], rawBox[3], rawBox[2])
                        val unletterboxed = CoordinateTransformer.unletterboxNormalizedBox(
                            box = letterboxedRect,
                            srcWidth = srcW,
                            srcHeight = srcH,
                            modelInputWidth = inputSize,
                            modelInputHeight = inputSize
                        )
                        detections.add(DetectedObject(category, score, unletterboxed))
                    }
                }
            }
        }

        val latencyMs = (System.nanoTime() - startTime) / 1_000_000
        return Pair(detections, latencyMs)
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

    /**
     * Maps NudeNet 18-class indices to our Child Safety Engine SafetyCategories.
     */
    private fun mapNudeNetClassToCategory(classId: Int): SafetyCategory? {
        return when (classId) {
            0 -> SafetyCategory.EXPLICIT_SEXUAL     // FEMALE_GENITALIA_COVERED (lingerie, bikini bottom)
            1 -> null                               // FACE_FEMALE (safe)
            2 -> SafetyCategory.NUDITY              // BUTTOCKS_EXPOSED
            3 -> SafetyCategory.NUDITY              // FEMALE_BREAST_EXPOSED
            4 -> SafetyCategory.EXPLICIT_SEXUAL     // FEMALE_GENITALIA_EXPOSED
            5 -> SafetyCategory.NUDITY              // MALE_BREAST_EXPOSED
            6 -> SafetyCategory.EXPLICIT_SEXUAL     // ANUS_EXPOSED
            7 -> null                               // FEET_EXPOSED (safe)
            8 -> null                               // BELLY_COVERED (safe, clothed midriff)
            9, 10 -> null                           // FEET_COVERED, ARMPITS_COVERED (safe)
            11 -> null                              // ARMPITS_EXPOSED (safe)
            12 -> null                              // FACE_MALE (safe)
            13 -> SafetyCategory.NUDITY             // BELLY_EXPOSED (bikini, crop top, bare stomach)
            14 -> SafetyCategory.EXPLICIT_SEXUAL    // MALE_GENITALIA_EXPOSED
            15 -> SafetyCategory.EXPLICIT_SEXUAL    // ANUS_COVERED
            16 -> SafetyCategory.NUDITY             // FEMALE_BREAST_COVERED (bikini top, bra, lingerie)
            17 -> SafetyCategory.NUDITY             // BUTTOCKS_COVERED (swimwear, underwear)
            else -> null
        }
    }

    fun close() {
        ortSession?.close()
        ortSession = null
        ortEnv?.close()
        ortEnv = null
        interpreter?.close()
        interpreter = null
        if (!fastBitmap.isRecycled) {
            fastBitmap.recycle()
        }
        if (!deepBitmap.isRecycled) {
            deepBitmap.recycle()
        }
        dynamicBitmap?.takeIf { !it.isRecycled }?.recycle()
        dynamicBitmap = null
    }
}
