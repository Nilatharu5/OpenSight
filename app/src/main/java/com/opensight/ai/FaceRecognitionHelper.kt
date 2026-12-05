package com.opensight.ai

import android.content.Context
import android.graphics.Bitmap
import org.tensorflow.lite.Interpreter
import org.tensorflow.lite.support.common.FileUtil
import org.tensorflow.lite.support.common.ops.NormalizeOp
import org.tensorflow.lite.support.image.ImageProcessor
import org.tensorflow.lite.support.image.TensorImage
import org.tensorflow.lite.support.image.ops.ResizeOp
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.ObjectInputStream
import java.io.ObjectOutputStream
import java.io.Serializable
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

class FaceRecognitionHelper(val context: Context) {

    private var interpreter: Interpreter? = null

    companion object {
        const val UNKNOWN = "Unknown"
        const val FACE_SIZE = 112
        const val EMBEDDING_SIZE = 192
        const val INPUT_MEAN = 127.5f
        const val INPUT_STD = 128.0f
        const val RECOGNITION_THRESHOLD = 0.68f
        const val RECOGNITION_MARGIN = 0.05f
        const val MAX_SAMPLES_PER_PERSON = 6
        const val MODEL_NAME = "mobile_face_net.tflite"
        const val STORE_NAME = "faces_database_v3.dat"

        val LEGACY_STORE_NAMES = arrayOf("faces_database.dat", "faces_database_v2.dat")

        var registeredFaces = HashMap<String, ArrayList<FaceSample>>()
    }

    class FaceSample(
        val embedding: FloatArray,
        val yaw: Float,
        val pitch: Float,
        val roll: Float,
        val eyeDistance: Float,
        val sharpness: Float,
        val brightness: Float,
        val createdAt: Long
    ) : Serializable {
        companion object {
            private const val serialVersionUID = 3L
        }
    }

    class SampleMeta(
        val yaw: Float,
        val pitch: Float,
        val roll: Float,
        val eyeDistance: Float,
        val sharpness: Float,
        val brightness: Float
    )

    class RecognitionResult(val name: String, val score: Float)

    init {
        setupInterpreter()
        if (registeredFaces.isEmpty()) {
            loadRegisteredFaces()
        }
    }

    private fun setupInterpreter() {
        try {
            val options = Interpreter.Options()
            options.setNumThreads(ObjectDetectorHelper.defaultThreadCount())
            interpreter = Interpreter(FileUtil.loadMappedFile(context, MODEL_NAME), options)
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    fun getFaceEmbedding(bitmap: Bitmap): FloatArray {
        val imageProcessor = ImageProcessor.Builder()
            .add(ResizeOp(FACE_SIZE, FACE_SIZE, ResizeOp.ResizeMethod.BILINEAR))
            .add(NormalizeOp(INPUT_MEAN, INPUT_STD))
            .build()

        var tensorImage = TensorImage.fromBitmap(bitmap)
        tensorImage = imageProcessor.process(tensorImage)

        val outputBuffer = ByteBuffer.allocateDirect(EMBEDDING_SIZE * 4)
        outputBuffer.order(ByteOrder.nativeOrder())
        interpreter?.run(tensorImage.buffer, outputBuffer)

        val embeddings = FloatArray(EMBEDDING_SIZE)
        outputBuffer.rewind()
        outputBuffer.asFloatBuffer().get(embeddings)

        return l2Normalize(embeddings)
    }

    fun recognize(bitmap: Bitmap): RecognitionResult {
        if (registeredFaces.isEmpty()) {
            return RecognitionResult(UNKNOWN, 0f)
        }

        val probe = getFaceEmbedding(bitmap)
        var bestName = ""
        var bestScore = -1f
        var secondScore = -1f

        for ((name, samples) in registeredFaces) {
            var personScore = -1f
            for (sample in samples) {
                val score = cosineSimilarity(probe, sample.embedding)
                if (score > personScore) {
                    personScore = score
                }
            }
            if (personScore > bestScore) {
                secondScore = bestScore
                bestScore = personScore
                bestName = name
            } else if (personScore > secondScore) {
                secondScore = personScore
            }
        }

        if (bestName.isEmpty() || bestScore < RECOGNITION_THRESHOLD) {
            return RecognitionResult(UNKNOWN, bestScore)
        }
        if (registeredFaces.size > 1 && secondScore > 0f && bestScore - secondScore < RECOGNITION_MARGIN) {
            return RecognitionResult(UNKNOWN, bestScore)
        }
        return RecognitionResult(bestName, bestScore)
    }

    fun registerFace(name: String, bitmap: Bitmap, meta: SampleMeta): Int {
        val embedding = getFaceEmbedding(bitmap)
        val sample = FaceSample(
            embedding,
            meta.yaw,
            meta.pitch,
            meta.roll,
            meta.eyeDistance,
            meta.sharpness,
            meta.brightness,
            System.currentTimeMillis()
        )
        val samples = registeredFaces.getOrPut(name) { ArrayList() }
        samples.add(sample)
        while (samples.size > MAX_SAMPLES_PER_PERSON) {
            samples.removeAt(0)
        }
        saveRegisteredFaces()
        return samples.size
    }

    fun sampleCount(name: String): Int {
        return registeredFaces[name]?.size ?: 0
    }

    fun describePerson(name: String): String {
        val samples = registeredFaces[name] ?: return "No photos stored for $name"

        var frontal = 0
        var leftTurn = 0
        var rightTurn = 0
        var sharpnessSum = 0f
        var brightnessSum = 0f
        var oldest = Long.MAX_VALUE

        for (sample in samples) {
            when {
                abs(sample.yaw) <= 12f -> frontal++
                sample.yaw > 0f -> rightTurn++
                else -> leftTurn++
            }
            sharpnessSum += sample.sharpness
            brightnessSum += sample.brightness
            if (sample.createdAt < oldest) {
                oldest = sample.createdAt
            }
        }

        val count = samples.size
        val formatter = SimpleDateFormat("d MMMM yyyy", Locale.getDefault())
        val added = if (oldest == Long.MAX_VALUE) "unknown" else formatter.format(Date(oldest))

        return name + ". " + count + " photos stored. " +
            frontal + " straight, " + rightTurn + " turned one way, " + leftTurn + " turned the other way. " +
            "Average sharpness " + (sharpnessSum / count).roundToInt() + ". " +
            "Average brightness " + (brightnessSum / count).roundToInt() + " out of 255. " +
            "First added on " + added
    }

    fun removeFace(name: String): Boolean {
        if (registeredFaces.containsKey(name)) {
            registeredFaces.remove(name)
            saveRegisteredFaces()
            return true
        }
        return false
    }

    fun getRegisteredFaceList(): List<String> {
        return registeredFaces.keys.sorted()
    }

    private fun l2Normalize(embeddings: FloatArray): FloatArray {
        var sum = 0f
        for (value in embeddings) {
            sum += value * value
        }
        val magnitude = sqrt(sum)
        if (magnitude > 0) {
            for (i in embeddings.indices) {
                embeddings[i] /= magnitude
            }
        }
        return embeddings
    }

    private fun cosineSimilarity(a: FloatArray, b: FloatArray): Float {
        if (a.size != b.size) return 0f
        var dotProduct = 0f
        for (i in a.indices) {
            dotProduct += a[i] * b[i]
        }
        return dotProduct
    }

    private fun saveRegisteredFaces() {
        try {
            val file = File(context.filesDir, STORE_NAME)
            FileOutputStream(file).use { fos ->
                ObjectOutputStream(fos).use { oos ->
                    oos.writeObject(registeredFaces)
                }
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    private fun loadRegisteredFaces() {
        val file = File(context.filesDir, STORE_NAME)
        if (file.exists()) {
            try {
                FileInputStream(file).use { fis ->
                    ObjectInputStream(fis).use { ois ->
                        @Suppress("UNCHECKED_CAST")
                        registeredFaces = ois.readObject() as HashMap<String, ArrayList<FaceSample>>
                    }
                }
                return
            } catch (e: Exception) {
                e.printStackTrace()
                registeredFaces = HashMap()
            }
        }
        clearLegacyStores()
    }

    private fun clearLegacyStores() {
        for (legacyName in LEGACY_STORE_NAMES) {
            try {
                val legacy = File(context.filesDir, legacyName)
                if (legacy.exists()) {
                    legacy.delete()
                }
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
    }
}
