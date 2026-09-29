package com.childsafety.engine.ai

import android.content.Context
import android.graphics.Bitmap
import com.childsafety.engine.policy.SafetyCategory
import org.tensorflow.lite.Interpreter
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel

/**
 * Tier 1: Tiny Safety Classifier (1–3 MB INT8 target).
 * Performs ultra-fast multi-label screening at 128x128 resolution.
 */
class TinySafetyClassifier(
    private val context: Context,
    private val modelAssetPath: String = "models/tiny_safety_classifier_int8.tflite",
    val triggerThreshold: Float = 0.20f // If any danger class >= 0.20, trigger Tier 2
) {
    companion object {
        const val INPUT_SIZE = 128
        private const val NUM_CLASSES = 10
    }

    private var interpreter: Interpreter? = null
    private var inputSize = INPUT_SIZE
    private var numClasses = NUM_CLASSES
    private var inputBuffer: ByteBuffer = ByteBuffer.allocateDirect(1 * INPUT_SIZE * INPUT_SIZE * 3).apply {
        order(ByteOrder.nativeOrder())
    }
    private var outputBuffer: Array<ByteArray> = Array(1) { ByteArray(NUM_CLASSES) }

    init {
        tryLoadModel()
    }

    private fun tryLoadModel() {
        try {
            val assetFileDescriptor = context.assets.openFd(modelAssetPath)
            val inputStream = FileInputStream(assetFileDescriptor.fileDescriptor)
            val fileChannel = inputStream.channel
            val startOffset = assetFileDescriptor.startOffset
            val declaredLength = assetFileDescriptor.declaredLength
            val modelBuffer = fileChannel.map(FileChannel.MapMode.READ_ONLY, startOffset, declaredLength)

            val options = Interpreter.Options().apply {
                setNumThreads(4)
                setUseNNAPI(false) // Fallback to CPU XNNPACK for reliable compatibility
            }
            val interp = Interpreter(modelBuffer, options)
            val inShape = interp.getInputTensor(0).shape()
            val outShape = interp.getOutputTensor(0).shape()

            inputSize = inShape.getOrNull(1) ?: INPUT_SIZE
            numClasses = outShape.getOrNull(1) ?: NUM_CLASSES

            inputBuffer = ByteBuffer.allocateDirect(1 * inputSize * inputSize * 3).apply {
                order(ByteOrder.nativeOrder())
            }
            outputBuffer = Array(1) { ByteArray(numClasses) }
            interpreter = interp
        } catch (e: Exception) {
            interpreter = null
        }
    }

    fun isModelLoaded(): Boolean = interpreter != null

    /**
     * Runs classification on 128x128 frame.
     */
    @Synchronized
    fun classify(bitmap: Bitmap): ClassificationResult {
        val startTime = System.nanoTime()

        val resized = if (bitmap.width == inputSize && bitmap.height == inputSize) {
            bitmap
        } else {
            Bitmap.createScaledBitmap(bitmap, inputSize, inputSize, true)
        }

        val probabilities: Map<SafetyCategory, Float>
        val activeInterpreter = interpreter

        if (activeInterpreter != null) {
            // Preprocess to INT8 normalized [0..255] or signed [-128..127]
            inputBuffer.rewind()
            val intValues = IntArray(inputSize * inputSize)
            resized.getPixels(intValues, 0, inputSize, 0, 0, inputSize, inputSize)

            for (pixel in intValues) {
                val r = (pixel shr 16) and 0xFF
                val g = (pixel shr 8) and 0xFF
                val b = pixel and 0xFF
                inputBuffer.put(r.toByte())
                inputBuffer.put(g.toByte())
                inputBuffer.put(b.toByte())
            }

            activeInterpreter.run(inputBuffer, outputBuffer)

            // Parse sigmoid INT8 outputs (quantized between -128..127 or 0..255)
            val resultMap = mutableMapOf<SafetyCategory, Float>()
            val classesToMap = minOf(numClasses, SafetyCategory.entries.size)
            for (i in 0 until classesToMap) {
                val rawVal = outputBuffer[0][i].toInt() and 0xFF
                val prob = rawVal / 255.0f
                resultMap[SafetyCategory.fromModelIndex(i)] = prob
            }
            probabilities = resultMap
        } else {
            // Synthetic / Mock baseline for development & performance harness
            probabilities = SafetyCategory.entries.associateWith { cat ->
                if (cat == SafetyCategory.SAFE) 0.96f else 0.02f
            }
        }

        val latencyMs = (System.nanoTime() - startTime) / 1_000_000

        var maxDangerProb = 0f
        var primaryCategory = SafetyCategory.SAFE

        for ((cat, prob) in probabilities) {
            if (cat != SafetyCategory.SAFE && prob > maxDangerProb) {
                maxDangerProb = prob
                primaryCategory = cat
            }
        }

        val requiresDeepScan = maxDangerProb >= triggerThreshold

        return ClassificationResult(
            categoryProbabilities = probabilities,
            maxSuspiciousProbability = maxDangerProb,
            primaryCategory = primaryCategory,
            requiresDeepScan = requiresDeepScan,
            latencyMs = latencyMs
        )
    }

    fun close() {
        interpreter?.close()
        interpreter = null
    }
}
