package com.opensight.ai

import android.content.Context
import android.graphics.Bitmap
import android.os.SystemClock
import android.util.Log
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.core.Delegate
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.objectdetector.ObjectDetector

class ObjectDetectorHelper(
    var threshold: Float = 0.5f,
    var maxResults: Int = 3,
    var modelName: String = MODEL_FAST,
    val context: Context,
    val objectDetectorListener: DetectorListener?
) {

    private var objectDetector: ObjectDetector? = null

    class DetectedObject(
        val label: String,
        val score: Float,
        val left: Float,
        val top: Float,
        val right: Float,
        val bottom: Float
    )

    interface DetectorListener {
        fun onError(error: String)
        fun onResults(
            results: List<DetectedObject>,
            inferenceTime: Long,
            imageHeight: Int,
            imageWidth: Int
        )
    }

    init {
        setupObjectDetector()
    }

    fun clearObjectDetector() {
        try {
            objectDetector?.close()
        } catch (e: Exception) {
            Log.e("OpenSight", "Detector close failed", e)
        }
        objectDetector = null
    }

    fun setupObjectDetector() {
        try {
            val baseOptions = BaseOptions.builder()
                .setModelAssetPath(modelName)
                .setDelegate(Delegate.CPU)
                .build()

            val options = ObjectDetector.ObjectDetectorOptions.builder()
                .setBaseOptions(baseOptions)
                .setScoreThreshold(threshold)
                .setMaxResults(maxResults)
                .setRunningMode(RunningMode.IMAGE)
                .build()

            objectDetector = ObjectDetector.createFromOptions(context, options)
        } catch (e: Exception) {
            objectDetector = null
            objectDetectorListener?.onError("Object detector failed to initialize")
            Log.e("OpenSight", "MediaPipe failed to load " + modelName, e)
        }
    }

    fun detect(image: Bitmap) {
        if (objectDetector == null) {
            setupObjectDetector()
        }
        val detector = objectDetector ?: return

        val started = SystemClock.uptimeMillis()
        val results = ArrayList<DetectedObject>()

        try {
            val mpImage = BitmapImageBuilder(image).build()
            val outcome = detector.detect(mpImage)
            for (detection in outcome.detections()) {
                val category = detection.categories().firstOrNull() ?: continue
                val box = detection.boundingBox()
                results.add(
                    DetectedObject(
                        category.categoryName(),
                        category.score(),
                        box.left,
                        box.top,
                        box.right,
                        box.bottom
                    )
                )
            }
        } catch (e: Exception) {
            Log.e("OpenSight", "Detection failed", e)
        }

        val inferenceTime = SystemClock.uptimeMillis() - started
        objectDetectorListener?.onResults(results, inferenceTime, image.height, image.width)
    }

    companion object {
        const val MODEL_FAST = "efficientdet_lite0.tflite"
        const val MODEL_ACCURATE = "efficientdet_lite2.tflite"

        fun defaultThreadCount(): Int {
            val cores = Runtime.getRuntime().availableProcessors()
            return cores.coerceIn(2, 4)
        }
    }
}
