package com.opensight.ai

import android.Manifest
import android.content.ContentValues
import android.content.Context
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.MediaStore
import android.os.Environment
import android.speech.tts.TextToSpeech
import android.util.Log
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.*
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.Face
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetectorOptions
import com.google.mlkit.vision.face.FaceLandmark
import com.google.android.gms.tasks.Tasks
import java.io.BufferedOutputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.roundToInt
import kotlin.math.sqrt

class MainActivity : AppCompatActivity(), TextToSpeech.OnInitListener, ObjectDetectorHelper.DetectorListener {

    private var imageAnalyzer: ImageAnalysis? = null
    private var cameraControl: CameraControl? = null 
    private lateinit var cameraExecutor: ExecutorService
    private lateinit var uploadExecutor: ExecutorService
    private lateinit var tts: TextToSpeech
    private lateinit var resultTextView: TextView
    private lateinit var prefs: SharedPreferences
    
    private var walkingDetector: ObjectDetectorHelper? = null
    private var sceneDetector: ObjectDetectorHelper? = null
    private lateinit var faceRecognitionHelper: FaceRecognitionHelper
    
    private var currentCameraSelector = CameraSelector.DEFAULT_BACK_CAMERA

    private val faceDetector = FaceDetection.getClient(
        FaceDetectorOptions.Builder()
            .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_FAST)
            .setLandmarkMode(FaceDetectorOptions.LANDMARK_MODE_ALL)
            .setClassificationMode(FaceDetectorOptions.CLASSIFICATION_MODE_ALL)
            .build()
    )

    private val developerName = "Tharindu Lakshan" 
    private val contactInfo = "\n\nContact Developer:\nWhatsApp: +94 743799814"
    private val dedicationText = "Dedicated to Nilakshi."

    private var isExploring = false
    private var isWalkingMode = false
    private var isFaceMode = false
    private var lastSpokenTime = 0L
    private var lastDetectedFaceBitmap: Bitmap? = null 
    private var currentCandidateFace: Bitmap? = null
    private var originalBrightness = -1f
    
    private var lastGuidanceCommand = ""
    private var lastGuidanceTime = 0L
    private var stableCommand = ""
    private var stableSince = 0L
    private var readySince = 0L
    private var lastAutoActionTime = 0L
    private var lastIdentifyTime = 0L
    private var lastIdentifiedName = ""
    private var lastFaceCount = 0
    private var candidateDistance = 0f
    private var isFaceCentered = false
    private var isVibrating = false
    private var vibrator: Vibrator? = null
    private var frameBitmap: Bitmap? = null
    private var isCollecting = false
    private var collectLabel = "scene"
    private var collectCount = 0
    private var lastCollectTime = 0L
    private val pendingUploads = ArrayList<String>()
    private var autoTorchOn = false
    private var candidateMeta: FaceRecognitionHelper.SampleMeta? = null
    private var enrollmentName: String? = null
    private var enrollmentStep = 0
    private var enrollmentSideYaw = 0f
    private var lastWalkingMessage = ""
    private var describeRequested = false
    private var pendingDescribe = false
    private var lastDetectTime = 0L
    private val trackedObjects = HashMap<String, TrackedObject>()
    private var lastFaceTime = 0L
    private val detectIntervalMs = 600L
    private val faceIntervalMs = 200L
    private val collectIntervalMs = 1500L

    private val exploreHandler = Handler(Looper.getMainLooper())
    private val exploreRunnable = object : Runnable {
        override fun run() {
            if (isExploring) {
                requestDescription(false)
                exploreHandler.postDelayed(this, 6000) 
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        prefs = getSharedPreferences("OpenSightPrefs", Context.MODE_PRIVATE)
        vibrator = obtainVibrator()

        applyWindowInsets()
        cameraExecutor = Executors.newSingleThreadExecutor()
        uploadExecutor = Executors.newSingleThreadExecutor()
        resultTextView = findViewById(R.id.tv_result)

        try {
            faceRecognitionHelper = FaceRecognitionHelper(this)
        } catch (e: Exception) {
            Toast.makeText(this, "Init Error", Toast.LENGTH_SHORT).show()
        }

        initializeTTS()

        if (allPermissionsGranted()) {
            startCamera()
        } else {
            requestPermissions.launch(REQUIRED_PERMISSIONS)
        }

        setupButtons()
    }

    private fun setHighBrightness(enable: Boolean) {
        val layout = window.attributes
        if (enable) {
            originalBrightness = layout.screenBrightness
            layout.screenBrightness = 1.0f 
            findViewById<View>(android.R.id.content).setBackgroundColor(Color.WHITE) 
        } else {
            layout.screenBrightness = originalBrightness 
            findViewById<View>(android.R.id.content).setBackgroundColor(Color.TRANSPARENT)
        }
        window.attributes = layout
    }

    private fun toggleTorch(enable: Boolean) {
        if (currentCameraSelector == CameraSelector.DEFAULT_BACK_CAMERA) {
            cameraControl?.enableTorch(enable)
        }
    }

    private fun setupButtons() {
        val btnAddFace = findViewById<Button>(R.id.btn_add_face)
        val btnImportFace = findViewById<Button>(R.id.btn_import_face)
        val btnSwitchCam = findViewById<Button>(R.id.btn_switch_camera)
        val btnIdentify = findViewById<Button>(R.id.btn_identify_face)

        btnSwitchCam.setOnClickListener {
            currentCameraSelector = if (currentCameraSelector == CameraSelector.DEFAULT_BACK_CAMERA) {
                announce("Switched to Front Camera")
                CameraSelector.DEFAULT_FRONT_CAMERA
            } else {
                announce("Switched to Back Camera")
                CameraSelector.DEFAULT_BACK_CAMERA
            }
            startCamera() 
        }

        findViewById<Button>(R.id.btn_capture).setOnClickListener {
            stopAllModes()
            requestDescription(true)
        }

        btnIdentify.setOnClickListener {
            if (currentCandidateFace == null) {
                speakNow(if (lastGuidanceCommand.isEmpty()) "No face in view" else lastGuidanceCommand)
                return@setOnClickListener
            }
            lastIdentifyTime = 0L
            lastIdentifiedName = ""
            speakNow("Checking")
            runIdentify()
        }

        findViewById<Button>(R.id.btn_walking).setOnClickListener {
            val btn = findViewById<Button>(R.id.btn_walking)
            if (isWalkingMode) {
                stopAllModes()
                announce("Walking mode stopped")
            } else {
                stopAllModes()
                isWalkingMode = true
                btn.text = "Stop Walking"
                announce("Walking mode started")
            }
        }

        findViewById<Button>(R.id.btn_face_mode).setOnClickListener {
            val btn = findViewById<Button>(R.id.btn_face_mode)
            if (isFaceMode) {
                stopAllModes()
                announce("Face mode stopped")
            } else {
                stopAllModes()
                isFaceMode = true
                btnAddFace.visibility = View.VISIBLE
                btnImportFace.visibility = View.VISIBLE
                btnIdentify.visibility = View.VISIBLE 
                btn.text = "Stop Face Mode"
                announce("Face mode started.")
            }
        }

        btnAddFace.setOnClickListener {
            if (enrollmentName == null) {
                showNameDialog()
            } else if (currentCandidateFace == null) {
                speakNow(if (lastGuidanceCommand.isEmpty()) "No face in view" else lastGuidanceCommand)
            } else {
                lastAutoActionTime = System.currentTimeMillis()
                isFaceCentered = false
                stableCommand = ""
                stopCenterVibration()
                captureEnrollmentPhoto()
            }
        }

        btnImportFace.setOnClickListener {
            registerGalleryLauncher.launch("image/*")
        }

        findViewById<Button>(R.id.btn_collect).setOnClickListener {
            if (isCollecting) {
                stopCollecting()
            } else {
                showCollectLabelDialog()
            }
        }

        findViewById<Button>(R.id.btn_manage_faces).setOnClickListener {
            showManageFacesDialog()
        }

        findViewById<Button>(R.id.btn_explore).setOnClickListener {
            val btn = findViewById<Button>(R.id.btn_explore)
            if (isExploring) {
                stopAllModes()
                announce("Explore stopped")
            } else {
                stopAllModes()
                isExploring = true
                exploreHandler.post(exploreRunnable)
                btn.text = "Stop Explore"
                announce("Explore started")
            }
        }

        findViewById<Button>(R.id.btn_gallery).setOnClickListener {
            stopAllModes()
            galleryLauncher.launch("image/*")
        }

        findViewById<Button>(R.id.btn_settings).setOnClickListener { showSettingsDialog() }
        findViewById<Button>(R.id.btn_about).setOnClickListener { showAboutDialog() }
    }

    private fun stopAllModes() {
        isExploring = false
        exploreHandler.removeCallbacks(exploreRunnable)
        findViewById<Button>(R.id.btn_explore).text = "Explore"

        isWalkingMode = false
        findViewById<Button>(R.id.btn_walking).text = "Walking Mode"

        isFaceMode = false
        stableCommand = ""
        lastIdentifiedName = ""
        lastFaceCount = 0
        candidateDistance = 0f
        if (isCollecting) {
            isCollecting = false
            findViewById<Button>(R.id.btn_collect).text = "Collect Training Photos"
        }
        isFaceCentered = false
        candidateMeta = null
        cancelEnrollment()
        stopCenterVibration()
        describeRequested = false
        pendingDescribe = false
        lastWalkingMessage = ""
        trackedObjects.clear()
        autoTorchOn = false
        toggleTorch(false)
        setHighBrightness(false)
        toggleTorch(false)
        
        findViewById<Button>(R.id.btn_face_mode).text = "Face Mode"
        findViewById<Button>(R.id.btn_add_face).visibility = View.GONE
        findViewById<Button>(R.id.btn_import_face).visibility = View.GONE
        findViewById<Button>(R.id.btn_identify_face).visibility = View.GONE
        lastDetectedFaceBitmap = null
        currentCandidateFace = null
    }

    private fun announce(text: String) {
        val volume = prefs.getFloat("tts_volume", 1.0f)
        val params = Bundle()
        params.putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, volume)
        tts.speak(text, TextToSpeech.QUEUE_ADD, params, null)
        runOnUiThread { resultTextView.text = text }
    }

    private fun speakImmediate(text: String) {
        val volume = prefs.getFloat("tts_volume", 1.0f)
        val params = Bundle()
        params.putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, volume)
        tts.speak(text, TextToSpeech.QUEUE_FLUSH, params, null)
    }

    private fun startCamera() {
        val cameraProviderFuture = ProcessCameraProvider.getInstance(this)
        cameraProviderFuture.addListener({
            val cameraProvider = cameraProviderFuture.get()
            val analyzer = ImageAnalysis.Builder()
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
                .build()

            analyzer.setAnalyzer(cameraExecutor) { image ->
                val now = System.currentTimeMillis()
                val wantDescribe = describeRequested
                val wantWalk = isWalkingMode && now - lastDetectTime >= detectIntervalMs
                val wantFace = isFaceMode && now - lastFaceTime >= faceIntervalMs
                val wantCollect = isCollecting && now - lastCollectTime >= collectIntervalMs

                if (!wantDescribe && !wantWalk && !wantFace && !wantCollect) {
                    image.close()
                    return@setAnalyzer
                }

                val rotation = image.imageInfo.rotationDegrees
                var frame: Bitmap? = null
                try {
                    frame = obtainFrameBitmap(image.width, image.height)
                    frame.copyPixelsFromBuffer(image.planes[0].buffer)
                } catch (e: Exception) {
                    frame = null
                    Log.e("OpenSight", "Frame copy failed", e)
                }
                image.close()

                val readyFrame = frame
                if (readyFrame == null) {
                    return@setAnalyzer
                }

                val upright = rotateBitmap(readyFrame, rotation)

                if (wantCollect) {
                    lastCollectTime = now
                    captureTrainingFrame(upright)
                }

                if (wantDescribe) {
                    describeRequested = false
                    pendingDescribe = true
                    accurateDetector().detect(upright)
                } else if (wantWalk) {
                    lastDetectTime = now
                    fastDetector().detect(upright)
                } else if (wantFace) {
                    lastFaceTime = now
                    processFaceDetection(upright)
                }
            }

            imageAnalyzer = analyzer

            try {
                cameraProvider.unbindAll()
                val camera = if (USE_CAMERA_PREVIEW) {
                    val preview = Preview.Builder().build()
                    preview.setSurfaceProvider(findViewById<PreviewView>(R.id.viewFinder).surfaceProvider)
                    cameraProvider.bindToLifecycle(this, currentCameraSelector, preview, analyzer)
                } else {
                    cameraProvider.bindToLifecycle(this, currentCameraSelector, analyzer)
                }
                cameraControl = camera.cameraControl 
            } catch (exc: Exception) {
                Log.e("OpenSight", "Binding failed", exc)
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun updateAutoTorch(frameBrightness: Float) {
        if (!isFaceMode) {
            if (autoTorchOn) {
                autoTorchOn = false
                toggleTorch(false)
            }
            return
        }
        if (!autoTorchOn && frameBrightness < AUTO_TORCH_ON_BRIGHTNESS) {
            autoTorchOn = true
            toggleTorch(true)
            speakImmediate("Light on")
        } else if (autoTorchOn && frameBrightness > AUTO_TORCH_OFF_BRIGHTNESS) {
            autoTorchOn = false
            toggleTorch(false)
        }
    }

    private fun computeFrameBrightness(bitmap: Bitmap): Float {
        val width = bitmap.width
        val height = bitmap.height
        if (width < 1 || height < 1) return 0f

        val rows = if (height < BRIGHTNESS_SAMPLE_ROWS) height else BRIGHTNESS_SAMPLE_ROWS
        val row = IntArray(width)
        var total = 0.0
        var samples = 0

        for (i in 0 until rows) {
            val y = if (rows == 1) 0 else (height - 1) * i / (rows - 1)
            bitmap.getPixels(row, 0, width, 0, y, width, 1)
            for (pixel in row) {
                total += luminance(pixel)
                samples++
            }
        }

        if (samples == 0) return 0f
        return (total / samples).toFloat()
    }

    private fun obtainFrameBitmap(width: Int, height: Int): Bitmap {
        val existing = frameBitmap
        if (existing != null && !existing.isRecycled && existing.width == width && existing.height == height) {
            return existing
        }
        val created = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        frameBitmap = created
        return created
    }

    private fun rotateBitmap(source: Bitmap, degrees: Int): Bitmap {
        if (degrees == 0) return source.copy(Bitmap.Config.ARGB_8888, false)
        val matrix = Matrix()
        matrix.postRotate(degrees.toFloat())
        return Bitmap.createBitmap(source, 0, 0, source.width, source.height, matrix, true)
    }

    @androidx.annotation.OptIn(ExperimentalGetImage::class) 
    private fun processFaceDetection(bitmap: Bitmap) {
        val frameBrightness = computeFrameBrightness(bitmap)
        updateAutoTorch(frameBrightness)
        val inputImage = InputImage.fromBitmap(bitmap, 0)

        faceDetector.process(inputImage)
            .addOnSuccessListener { faces ->
                if (faces.isEmpty()) {
                    handleNoFace()
                    return@addOnSuccessListener
                }

                val face = faces.maxByOrNull { it.boundingBox.width() * it.boundingBox.height() } ?: faces[0]
                val bounds = face.boundingBox

                val relaxed = isFaceCentered
                val limitX = bitmap.width * (if (relaxed) CENTER_EXIT_RATIO else CENTER_ENTER_RATIO)
                val limitY = bitmap.height * (if (relaxed) CENTER_EXIT_RATIO else CENTER_ENTER_RATIO)
                val minWidth = if (relaxed) MIN_FACE_WIDTH_RATIO - FACE_SIZE_SLACK else MIN_FACE_WIDTH_RATIO
                val maxWidth = if (relaxed) MAX_FACE_WIDTH_RATIO + FACE_SIZE_SLACK else MAX_FACE_WIDTH_RATIO

                val diffX = bounds.centerX() - bitmap.width / 2f
                val diffY = bounds.centerY() - bitmap.height / 2f
                val widthRatio = bounds.width() / bitmap.width.toFloat()

                val yaw = face.headEulerAngleY
                val pitch = face.headEulerAngleX
                val roll = face.headEulerAngleZ
                val leftEyeOpen = face.leftEyeOpenProbability ?: 1f
                val rightEyeOpen = face.rightEyeOpenProbability ?: 1f

                val aligned = alignFace(bitmap, face)
                val sharpness = if (aligned != null) computeSharpness(aligned) else 0f
                val brightness = if (aligned != null) computeBrightness(aligned) else 0f
                val eyePixels = eyeDistance(face)

                currentCandidateFace = aligned
                lastDetectedFaceBitmap = aligned
                candidateDistance = faceDistanceMetres(eyePixels, bitmap.width, bitmap.height)
                candidateMeta = FaceRecognitionHelper.SampleMeta(
                    yaw, pitch, roll, eyePixels, sharpness, brightness
                )

                if (faces.size != lastFaceCount) {
                    val countText = if (faces.size == 1) "One face" else faces.size.toString() + " faces"
                    if (speakGuidance(countText + ", " + faceDistancePhrase(candidateDistance))) {
                        lastFaceCount = faces.size
                    }
                }

                val command = when {
                    abs(diffX) >= limitX && abs(diffX) > abs(diffY) ->
                        if (diffX < 0) "Move left" else "Move right"
                    abs(diffY) >= limitY ->
                        if (diffY < 0) "Move up" else "Move down"
                    abs(diffX) >= limitX ->
                        if (diffX < 0) "Move left" else "Move right"
                    widthRatio < minWidth -> "Move closer"
                    widthRatio > maxWidth -> "Move back"
                    aligned == null -> "Eyes not clear"
                    leftEyeOpen < MIN_EYE_OPEN || rightEyeOpen < MIN_EYE_OPEN -> "Open your eyes"
                    abs(roll) > MAX_ROLL_DEGREES -> "Hold your head straight"
                    abs(pitch) > MAX_PITCH_DEGREES -> "Do not look up or down"
                    brightness < MIN_BRIGHTNESS && !autoTorchOn -> "Too dark, find more light"
                    brightness > MAX_BRIGHTNESS -> "Too bright"
                    sharpness < MIN_SHARPNESS -> "Hold the phone steady"
                    else -> poseCommand(yaw, relaxed)
                }

                applyGuidance(command)
            }
            .addOnFailureListener {
                handleNoFace()
            }
    }

    private fun poseCommand(yaw: Float, relaxed: Boolean): String {
        if (enrollmentName == null) return COMMAND_READY

        val frontalLimit = if (relaxed) FRONTAL_YAW_LIMIT + YAW_SLACK else FRONTAL_YAW_LIMIT
        val minSide = if (relaxed) MIN_SIDE_YAW - YAW_SLACK else MIN_SIDE_YAW
        val maxSide = if (relaxed) MAX_SIDE_YAW + YAW_SLACK else MAX_SIDE_YAW

        return when (enrollmentStep) {
            0 -> if (abs(yaw) <= frontalLimit) COMMAND_READY else "Look straight at the camera"
            1 -> when {
                abs(yaw) < minSide -> "Turn your head slowly to one side"
                abs(yaw) > maxSide -> "Turn back a little"
                else -> COMMAND_READY
            }
            2 -> when {
                yaw * enrollmentSideYaw > 0f -> "Turn your head to the other side"
                abs(yaw) < minSide -> "Turn your head to the other side"
                abs(yaw) > maxSide -> "Turn back a little"
                else -> COMMAND_READY
            }
            else -> COMMAND_READY
        }
    }

    private fun applyGuidance(command: String) {
        val now = System.currentTimeMillis()

        if (command != stableCommand) {
            stableCommand = command
            stableSince = now
            return
        }

        if (now - stableSince < GUIDANCE_STABLE_MS) return

        if (command == COMMAND_READY) {
            if (!isFaceCentered) {
                isFaceCentered = true
                readySince = now
                startCenterVibration()
                speakGuidance(if (enrollmentName != null) "Hold still" else "Face found")
            }
            if (now - readySince >= HOLD_TO_CAPTURE_MS) {
                handleAutoAction(now)
            }
            return
        }

        if (isFaceCentered) {
            isFaceCentered = false
            stopCenterVibration()
        }

        if (command.isNotEmpty()) {
            speakGuidance(command)
        }
    }

    private fun handleNoFace() {
        currentCandidateFace = null
        lastDetectedFaceBitmap = null
        candidateMeta = null
        candidateDistance = 0f
        lastFaceCount = 0

        if (isFaceCentered) {
            isFaceCentered = false
            stopCenterVibration()
        }

        val now = System.currentTimeMillis()
        if (stableCommand != COMMAND_NO_FACE) {
            stableCommand = COMMAND_NO_FACE
            stableSince = now
            return
        }
        if (now - stableSince < GUIDANCE_STABLE_MS) return
        speakGuidance("No face in view")
    }

    private fun handleAutoAction(now: Long) {
        if (now - lastAutoActionTime < AUTO_ACTION_COOLDOWN_MS) return
        lastAutoActionTime = now

        isFaceCentered = false
        stableCommand = ""
        stopCenterVibration()

        if (enrollmentName != null) {
            captureEnrollmentPhoto()
        } else {
            runIdentify()
        }
    }

    private fun speakGuidance(text: String): Boolean {
        val now = System.currentTimeMillis()

        if (text == lastGuidanceCommand && now - lastGuidanceTime < GUIDANCE_REPEAT_MS) return false
        if (now - lastGuidanceTime < GUIDANCE_MIN_GAP_MS) return false
        if (isSpeakingNow() && now - lastGuidanceTime < GUIDANCE_MAX_WAIT_MS) return false

        lastGuidanceCommand = text
        lastGuidanceTime = now
        speakImmediate(text)
        return true
    }

    private fun faceDistanceMetres(eyePixels: Float, imageWidth: Int, imageHeight: Int): Float {
        if (eyePixels < 2f) return 0f
        val longestSide = if (imageWidth > imageHeight) imageWidth else imageHeight
        val focalPixels = FOCAL_FACTOR * longestSide
        val distance = EYE_SEPARATION_METRES * focalPixels / eyePixels
        if (distance < MIN_FACE_DISTANCE || distance > MAX_FACE_DISTANCE) return 0f
        return distance
    }

    private fun faceDistancePhrase(metres: Float): String {
        if (metres <= 0f) return "distance unknown"
        if (metres < 0.4f) return "very close"
        if (metres < 0.75f) return "half a metre"
        if (metres < 1.25f) return "one metre"
        if (metres < 1.75f) return "one and a half metres"
        return metres.roundToInt().toString() + " metres"
    }

    private fun speakNow(text: String) {
        lastGuidanceCommand = text
        lastGuidanceTime = System.currentTimeMillis()
        speakImmediate(text)
    }

    private fun isSpeakingNow(): Boolean {
        return try {
            ::tts.isInitialized && tts.isSpeaking
        } catch (e: Exception) {
            false
        }
    }

    private fun runIdentify() {
        val candidate = currentCandidateFace ?: return
        val distanceAtScan = candidateDistance

        cameraExecutor.execute {
            try {
                val result = faceRecognitionHelper.recognize(candidate)
                val now = System.currentTimeMillis()
                runOnUiThread {
                    if (result.name == FaceRecognitionHelper.UNKNOWN) {
                        if (now - lastIdentifyTime > IDENTIFY_REPEAT_MS) {
                            lastIdentifyTime = now
                            lastIdentifiedName = ""
                            speakNow("Unknown person, " + faceDistancePhrase(distanceAtScan))
                        }
                    } else {
                        if (result.name != lastIdentifiedName || now - lastIdentifyTime > IDENTIFY_REPEAT_MS) {
                            lastIdentifyTime = now
                            lastIdentifiedName = result.name
                            speakNow(result.name + ", " + faceDistancePhrase(distanceAtScan))
                        }
                    }
                }
            } catch (e: Exception) {
                runOnUiThread { speakNow("Recognition error") }
            }
        }
    }

    private fun eyeDistance(face: Face): Float {
        val a = face.getLandmark(FaceLandmark.RIGHT_EYE)?.position ?: return 0f
        val b = face.getLandmark(FaceLandmark.LEFT_EYE)?.position ?: return 0f
        val dx = b.x - a.x
        val dy = b.y - a.y
        return sqrt(dx * dx + dy * dy)
    }

    private fun computeBrightness(bitmap: Bitmap): Float {
        val width = bitmap.width
        val height = bitmap.height
        val pixels = IntArray(width * height)
        bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
        var total = 0.0
        for (pixel in pixels) {
            total += luminance(pixel)
        }
        return (total / pixels.size).toFloat()
    }

    private fun computeSharpness(bitmap: Bitmap): Float {
        val width = bitmap.width
        val height = bitmap.height
        if (width < 3 || height < 3) return 0f

        val pixels = IntArray(width * height)
        bitmap.getPixels(pixels, 0, width, 0, 0, width, height)

        var sum = 0.0
        var sumSquares = 0.0
        var count = 0

        for (y in 1 until height - 1) {
            for (x in 1 until width - 1) {
                val index = y * width + x
                val value = 4.0 * luminance(pixels[index]) -
                    luminance(pixels[index - 1]) -
                    luminance(pixels[index + 1]) -
                    luminance(pixels[index - width]) -
                    luminance(pixels[index + width])
                sum += value
                sumSquares += value * value
                count++
            }
        }

        if (count == 0) return 0f
        val mean = sum / count
        return ((sumSquares / count) - mean * mean).toFloat()
    }

    private fun luminance(pixel: Int): Double {
        val r = (pixel shr 16) and 0xFF
        val g = (pixel shr 8) and 0xFF
        val b = pixel and 0xFF
        return 0.299 * r + 0.587 * g + 0.114 * b
    }

    private fun applyWindowInsets() {
        val root = findViewById<View>(R.id.rootLayout) ?: return
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, windowInsets ->
            val bars = windowInsets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            windowInsets
        }
        ViewCompat.requestApplyInsets(root)
    }

    private fun obtainVibrator(): Vibrator? {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val manager = getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager
                manager.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
            }
        } catch (e: Exception) {
            null
        }
    }

    private fun startCenterVibration() {
        if (isVibrating) return
        val device = vibrator ?: return
        if (!device.hasVibrator()) return
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                device.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 140, 110), 0))
            } else {
                @Suppress("DEPRECATION")
                device.vibrate(longArrayOf(0, 140, 110), 0)
            }
            isVibrating = true
        } catch (e: Exception) {
            isVibrating = false
        }
    }

    private fun stopCenterVibration() {
        if (!isVibrating) return
        try {
            vibrator?.cancel()
        } catch (e: Exception) {
            vibrator = null
        }
        isVibrating = false
    }

    private fun alignFace(source: Bitmap, face: Face): Bitmap? {
        val imageLeftEye = face.getLandmark(FaceLandmark.RIGHT_EYE)?.position ?: return null
        val imageRightEye = face.getLandmark(FaceLandmark.LEFT_EYE)?.position ?: return null

        val dx = imageRightEye.x - imageLeftEye.x
        val dy = imageRightEye.y - imageLeftEye.y
        val sourceDistance = sqrt(dx * dx + dy * dy)
        if (sourceDistance < 8f) return null

        val targetDx = TARGET_RIGHT_EYE_X - TARGET_LEFT_EYE_X
        val targetDy = TARGET_RIGHT_EYE_Y - TARGET_LEFT_EYE_Y
        val targetDistance = sqrt(targetDx * targetDx + targetDy * targetDy)

        val scale = targetDistance / sourceDistance
        val sourceAngle = Math.toDegrees(atan2(dy.toDouble(), dx.toDouble())).toFloat()
        val targetAngle = Math.toDegrees(atan2(targetDy.toDouble(), targetDx.toDouble())).toFloat()

        val matrix = Matrix()
        matrix.postTranslate(-imageLeftEye.x, -imageLeftEye.y)
        matrix.postRotate(targetAngle - sourceAngle)
        matrix.postScale(scale, scale)
        matrix.postTranslate(TARGET_LEFT_EYE_X, TARGET_LEFT_EYE_Y)

        return try {
            val output = Bitmap.createBitmap(
                FaceRecognitionHelper.FACE_SIZE,
                FaceRecognitionHelper.FACE_SIZE,
                Bitmap.Config.ARGB_8888
            )
            val canvas = Canvas(output)
            canvas.drawColor(Color.BLACK)
            canvas.drawBitmap(source, matrix, Paint(Paint.FILTER_BITMAP_FLAG))
            output
        } catch (e: Exception) {
            null
        }
    }

    private fun showCollectLabelDialog() {
        val input = EditText(this)
        input.hint = "What are you recording"
        AlertDialog.Builder(this)
            .setTitle("Training photo label")
            .setMessage("Type what is mainly in front of you, for example open drain, steps, pole, bus")
            .setView(input)
            .setPositiveButton("Start") { _, _ ->
                val label = input.text.toString().trim()
                if (label.isEmpty()) {
                    announce("Label cannot be empty")
                    return@setPositiveButton
                }
                startCollecting(label)
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun startCollecting(label: String) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            requestStoragePermission.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
            return
        }

        stopAllModes()
        collectLabel = label.lowercase(Locale.US).replace(Regex("[^a-z0-9]+"), "_").trim('_')
        if (collectLabel.isEmpty()) {
            collectLabel = "scene"
        }
        collectCount = 0
        lastCollectTime = 0L
        isCollecting = true
        findViewById<Button>(R.id.btn_collect).text = "Stop Collecting"
        announce("Collecting photos of " + label + ". Walk slowly and point the phone forward")
    }

    private fun stopCollecting() {
        if (!isCollecting) return
        isCollecting = false
        findViewById<Button>(R.id.btn_collect).text = "Collect Training Photos"
        announce("Stopped. " + collectCount + " photos saved in Pictures, OpenSight Training folder")

        if (!uploadsConfigured()) {
            announce("Sending is switched off in this build. Reason: " + BuildConfig.UP_STATUS)
            synchronized(pendingUploads) { pendingUploads.clear() }
            return
        }

        offerUpload()
    }

    private fun captureTrainingFrame(upright: Bitmap) {
        val privateFrame = blurFaces(upright)
        val saved = saveTrainingImage(privateFrame, collectLabel)
        if (saved == null) {
            runOnUiThread {
                isCollecting = false
                findViewById<Button>(R.id.btn_collect).text = "Collect Training Photos"
                announce("Could not save the photo. Collection stopped")
            }
            return
        }
        synchronized(pendingUploads) { pendingUploads.add(saved) }
        collectCount = collectCount + 1
        val reached = collectCount
        if (reached % COLLECT_ANNOUNCE_EVERY == 0) {
            runOnUiThread { announce(reached.toString() + " photos") }
        }
    }

    private fun blurFaces(bitmap: Bitmap): Bitmap {
        return try {
            val faces = Tasks.await(
                faceDetector.process(InputImage.fromBitmap(bitmap, 0)), 3, TimeUnit.SECONDS
            )
            if (faces.isEmpty()) {
                return bitmap
            }

            val output = bitmap.copy(Bitmap.Config.ARGB_8888, true)
            val canvas = Canvas(output)

            for (face in faces) {
                val box = face.boundingBox
                val left = box.left.coerceIn(0, output.width - 1)
                val top = box.top.coerceIn(0, output.height - 1)
                val right = box.right.coerceIn(left + 1, output.width)
                val bottom = box.bottom.coerceIn(top + 1, output.height)
                val width = right - left
                val height = bottom - top
                if (width < 4 || height < 4) continue

                val region = Bitmap.createBitmap(output, left, top, width, height)
                val tiny = Bitmap.createScaledBitmap(region, PIXELATE_SIZE, PIXELATE_SIZE, true)
                val blurred = Bitmap.createScaledBitmap(tiny, width, height, false)
                canvas.drawBitmap(blurred, left.toFloat(), top.toFloat(), null)
            }

            output
        } catch (e: Exception) {
            Log.e("OpenSight", "Face blur failed", e)
            bitmap
        }
    }

    private fun deviceTag(): String {
        var tag = prefs.getString("device_tag", null)
        if (tag == null) {
            tag = UUID.randomUUID().toString().replace("-", "").substring(0, 8)
            prefs.edit().putString("device_tag", tag).apply()
        }
        return tag
    }

    private fun uploadKey(): String {
        val data = BuildConfig.UP_DATA
        val mask = BuildConfig.UP_MASK
        if (data.isEmpty() || data.size != mask.size) return ""
        val raw = ByteArray(data.size)
        for (i in data.indices) {
            raw[i] = (data[i].toInt() xor mask[i].toInt()).toByte()
        }
        return String(raw, Charsets.US_ASCII)
    }

    private fun uploadsConfigured(): Boolean {
        return BuildConfig.UP_URL.isNotEmpty() && uploadKey().isNotEmpty()
    }

    private fun uploadsAvailable(): Boolean {
        return uploadsConfigured() && synchronized(pendingUploads) { pendingUploads.isNotEmpty() }
    }

    private fun sendingStatusText(): String {
        if (uploadsConfigured()) {
            return "Photo sending is ready. Server " + BuildConfig.UP_URL
        }
        return "Photo sending is off. Reason: " + BuildConfig.UP_STATUS
    }

    private fun offerUpload() {
        if (!uploadsAvailable()) return

        val count = synchronized(pendingUploads) { pendingUploads.size }

        if (!prefs.getBoolean("upload_consent", false)) {
            AlertDialog.Builder(this)
                .setTitle("Help improve OpenSight")
                .setMessage(
                    "Your photos can be sent to the OpenSight developer so the app can learn to " +
                    "recognise Sri Lankan roads, drains, steps and poles. Faces in every photo are " +
                    "blurred on your phone before anything is sent. Nothing is sent unless you " +
                    "press Send each time. You can say no and keep using the app normally."
                )
                .setPositiveButton("I agree") { _, _ ->
                    prefs.edit().putBoolean("upload_consent", true).apply()
                    confirmUpload(count)
                }
                .setNegativeButton("No thanks") { _, _ ->
                    synchronized(pendingUploads) { pendingUploads.clear() }
                    announce("Photos kept only on this phone")
                }
                .show()
            return
        }

        confirmUpload(count)
    }

    private fun confirmUpload(count: Int) {
        val minutes = (count * UPLOAD_GAP_MS / 60000L) + 1
        AlertDialog.Builder(this)
            .setTitle("Send photos")
            .setMessage(
                "Send " + count + " photos now? This uses your internet connection and takes " +
                "about " + minutes + " minutes. Keep the app open."
            )
            .setPositiveButton("Send") { _, _ -> startUpload() }
            .setNegativeButton("Not now") { _, _ ->
                synchronized(pendingUploads) { pendingUploads.clear() }
                announce("Photos kept only on this phone")
            }
            .show()
    }

    private fun startUpload() {
        val batch = synchronized(pendingUploads) {
            val copy = ArrayList(pendingUploads)
            pendingUploads.clear()
            copy
        }
        if (batch.isEmpty()) return

        val label = collectLabel
        val tag = deviceTag()
        announce("Sending " + batch.size + " photos")

        uploadExecutor.execute {
            var sent = 0
            var failed = 0
            for (index in batch.indices) {
                if (uploadOne(batch[index], label, tag, index + 1)) {
                    sent = sent + 1
                } else {
                    failed = failed + 1
                }
                if (index < batch.size - 1) {
                    try {
                        Thread.sleep(UPLOAD_GAP_MS)
                    } catch (e: InterruptedException) {
                        Thread.currentThread().interrupt()
                        break
                    }
                }
            }
            val doneCount = sent
            val failCount = failed
            runOnUiThread {
                if (failCount == 0) {
                    announce("Sent " + doneCount + " photos. Thank you")
                } else {
                    announce("Sent " + doneCount + " photos. " + failCount + " could not be sent")
                }
            }
        }
    }

    private fun uploadOne(source: String, label: String, tag: String, index: Int): Boolean {
        val bytes = try {
            contentResolver.openInputStream(Uri.parse(source))?.use { it.readBytes() }
        } catch (e: Exception) {
            null
        } ?: return false

        var attempt = 0
        while (attempt < UPLOAD_ATTEMPTS) {
            attempt = attempt + 1
            val outcome = sendDocument(bytes, label, tag, index)
            if (outcome == 0) return true
            if (outcome < 0) return false
            try {
                Thread.sleep(outcome * 1000L)
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                return false
            }
        }
        return false
    }

    private fun sendDocument(bytes: ByteArray, label: String, tag: String, index: Int): Int {
        val key = uploadKey()
        if (key.isEmpty()) return -1

        val boundary = "OpenSightBoundary" + System.currentTimeMillis()
        val fileName = label + "_" + tag + "_" + index + ".jpg"
        var connection: HttpURLConnection? = null

        return try {
            connection = URL(BuildConfig.UP_URL)
                .openConnection() as HttpURLConnection
            connection.requestMethod = "POST"
            connection.doOutput = true
            connection.connectTimeout = 20000
            connection.readTimeout = 60000
            connection.setRequestProperty("Content-Type", "multipart/form-data; boundary=" + boundary)
            connection.setRequestProperty("X-Upload-Key", key)

            val stream = DataOutputStream(BufferedOutputStream(connection.outputStream))
            writeTextPart(stream, boundary, "label", label)
            writeTextPart(stream, boundary, "device", tag)
            stream.writeBytes("--" + boundary + "\r\n")
            stream.writeBytes("Content-Disposition: form-data; name=\"photo\"; filename=\"" + fileName + "\"\r\n")
            stream.writeBytes("Content-Type: image/jpeg\r\n\r\n")
            stream.write(bytes)
            stream.writeBytes("\r\n--" + boundary + "--\r\n")
            stream.flush()
            stream.close()

            val code = connection.responseCode
            if (code in 200..299) {
                0
            } else if (code == 429) {
                retryAfterSeconds(connection)
            } else {
                Log.e("OpenSight", "Server rejected upload with code " + code)
                -1
            }
        } catch (e: Exception) {
            Log.e("OpenSight", "Upload failed", e)
            -1
        } finally {
            connection?.disconnect()
        }
    }

    private fun retryAfterSeconds(connection: HttpURLConnection): Int {
        return try {
            val body = connection.errorStream?.bufferedReader()?.use { it.readText() } ?: ""
            val match = Regex("\"retry_after\"\\s*:\\s*(\\d+)").find(body)
            val seconds = match?.groupValues?.get(1)?.toIntOrNull() ?: DEFAULT_RETRY_SECONDS
            seconds.coerceIn(1, MAX_RETRY_SECONDS)
        } catch (e: Exception) {
            DEFAULT_RETRY_SECONDS
        }
    }

    private fun writeTextPart(stream: DataOutputStream, boundary: String, name: String, value: String) {
        stream.writeBytes("--" + boundary + "\r\n")
        stream.writeBytes("Content-Disposition: form-data; name=\"" + name + "\"\r\n\r\n")
        stream.write(value.toByteArray(Charsets.UTF_8))
        stream.writeBytes("\r\n")
    }

    private fun saveTrainingImage(bitmap: Bitmap, label: String): String? {
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date())
        val fileName = label + "_" + stamp + ".jpg"
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val values = ContentValues()
                values.put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
                values.put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                values.put(
                    MediaStore.Images.Media.RELATIVE_PATH,
                    Environment.DIRECTORY_PICTURES + "/OpenSightTraining"
                )
                val uri = contentResolver.insert(
                    MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values
                ) ?: return null
                val written = contentResolver.openOutputStream(uri)?.use { stream ->
                    bitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, stream)
                } ?: false
                if (written) uri.toString() else null
            } else {
                val directory = File(
                    Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES),
                    "OpenSightTraining"
                )
                if (!directory.exists() && !directory.mkdirs()) {
                    return null
                }
                val target = File(directory, fileName)
                FileOutputStream(target).use { stream ->
                    bitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, stream)
                }
                Uri.fromFile(target).toString()
            }
        } catch (e: Exception) {
            Log.e("OpenSight", "Training save failed", e)
            null
        }
    }

    private fun showNameDialog() {
        val input = EditText(this)
        input.hint = "Name"
        AlertDialog.Builder(this)
            .setTitle("Name this person")
            .setView(input)
            .setPositiveButton("Start") { _, _ ->
                val name = input.text.toString().trim()
                if (name.isEmpty()) {
                    announce("Name cannot be empty")
                    return@setPositiveButton
                }
                startEnrollment(name)
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun startEnrollment(name: String) {
        enrollmentName = name
        enrollmentStep = 0
        enrollmentSideYaw = 0f
        lastGuidanceCommand = ""
        stableCommand = ""
        isFaceCentered = false
        lastAutoActionTime = System.currentTimeMillis()
        speakNow("Adding " + name + ". Three photos. Follow the voice, the phone takes each photo by itself when you hold still")
    }

    private fun cancelEnrollment() {
        enrollmentName = null
        enrollmentStep = 0
        enrollmentSideYaw = 0f
        stableCommand = ""
        isFaceCentered = false
    }

    private fun captureEnrollmentPhoto() {
        val name = enrollmentName ?: return
        val shot = currentCandidateFace
        val meta = candidateMeta

        if (shot == null || meta == null) {
            speakNow(if (lastGuidanceCommand.isEmpty()) "Waiting for a clear face" else lastGuidanceCommand)
            return
        }

        stopCenterVibration()
        pulseAlert()

        val step = enrollmentStep
        if (step == 1) {
            enrollmentSideYaw = meta.yaw
        }

        cameraExecutor.execute {
            val count = faceRecognitionHelper.registerFace(name, shot, meta)
            runOnUiThread {
                enrollmentStep = step + 1
                lastGuidanceCommand = ""
                stableCommand = ""
                when (enrollmentStep) {
                    1 -> speakNow("Photo 1 saved. Now turn your head slowly to one side")
                    2 -> speakNow("Photo 2 saved. Now turn your head to the other side")
                    else -> {
                        cancelEnrollment()
                        speakNow("Done. " + name + " saved with " + count + " photos")
                    }
                }
            }
        }
    }

    private fun saveSingleSample(name: String, bitmap: Bitmap, meta: FaceRecognitionHelper.SampleMeta) {
        cameraExecutor.execute {
            val count = faceRecognitionHelper.registerFace(name, bitmap, meta)
            runOnUiThread {
                announce("Saved " + name + ". " + count + " photos stored")
            }
        }
    }

    private fun showManageFacesDialog() {
        val faces = faceRecognitionHelper.getRegisteredFaceList()
        if (faces.isEmpty()) {
            announce("No saved faces found")
            return
        }
        val faceArray = faces.map { it as CharSequence }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Manage Faces")
            .setItems(faceArray) { _, which ->
                showPersonOptions(faces[which])
            }
            .show()
    }

    private fun showPersonOptions(name: String) {
        val options = arrayOf<CharSequence>("Add more photos", "Face details", "Delete")
        AlertDialog.Builder(this)
            .setTitle(name)
            .setItems(options) { _, which ->
                when (which) {
                    0 -> {
                        if (!isFaceMode) {
                            announce("Start Face Mode first")
                        } else {
                            startEnrollment(name)
                        }
                    }
                    1 -> announce(faceRecognitionHelper.describePerson(name))
                    2 -> showDeleteConfirmDialog(name)
                }
            }
            .show()
    }

    private fun showDeleteConfirmDialog(name: String) {
        AlertDialog.Builder(this)
            .setTitle("Delete " + name + "?")
            .setMessage("This removes all stored photos for " + name)
            .setPositiveButton("Yes") { _, _ ->
                if (faceRecognitionHelper.removeFace(name)) {
                    announce("Deleted " + name)
                }
            }
            .setNegativeButton("No", null)
            .show()
    }

    private fun showImportNameDialog(bitmap: Bitmap, meta: FaceRecognitionHelper.SampleMeta) {
        val input = EditText(this)
        input.hint = "Name"
        AlertDialog.Builder(this)
            .setTitle("Name this person")
            .setView(input)
            .setPositiveButton("Save") { _, _ ->
                val name = input.text.toString().trim()
                if (name.isEmpty()) {
                    announce("Name cannot be empty")
                    return@setPositiveButton
                }
                saveSingleSample(name, bitmap, meta)
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private val registerGalleryLauncher = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        uri?.let {
            try {
                val inputStream = contentResolver.openInputStream(it)
                val bitmap = BitmapFactory.decodeStream(inputStream)
                announce("Processing photo...")
                
                val inputImage = InputImage.fromBitmap(bitmap, 0)
                faceDetector.process(inputImage)
                    .addOnSuccessListener { faces ->
                        val face = faces.maxByOrNull { it.boundingBox.width() * it.boundingBox.height() }
                        if (face == null) {
                            announce("No face found")
                            return@addOnSuccessListener
                        }
                        val aligned = alignFace(bitmap, face)
                        if (aligned == null) {
                            announce("Eyes not clear in this photo")
                            return@addOnSuccessListener
                        }
                        val meta = FaceRecognitionHelper.SampleMeta(
                            face.headEulerAngleY,
                            face.headEulerAngleX,
                            face.headEulerAngleZ,
                            eyeDistance(face),
                            computeSharpness(aligned),
                            computeBrightness(aligned)
                        )
                        showImportNameDialog(aligned, meta)
                    }
            } catch (e: Exception) { announce("Error loading image") }
        }
    }

    private val galleryLauncher = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        uri?.let {
            try {
                val inputStream = contentResolver.openInputStream(it)
                val bitmap = BitmapFactory.decodeStream(inputStream)
                announce("Analyzing")
                pendingDescribe = true
                cameraExecutor.execute { accurateDetector().detect(bitmap) }
            } catch (e: Exception) { announce("Error loading image") }
        }
    }

    private fun fastDetector(): ObjectDetectorHelper {
        var detector = walkingDetector
        if (detector == null) {
            detector = ObjectDetectorHelper(
                threshold = WALKING_MIN_SCORE,
                maxResults = 5,
                modelName = ObjectDetectorHelper.MODEL_FAST,
                context = this,
                objectDetectorListener = this
            )
            walkingDetector = detector
        }
        return detector
    }

    private fun accurateDetector(): ObjectDetectorHelper {
        var detector = sceneDetector
        if (detector == null) {
            detector = ObjectDetectorHelper(
                threshold = DESCRIBE_MIN_SCORE,
                maxResults = 8,
                modelName = ObjectDetectorHelper.MODEL_ACCURATE,
                context = this,
                objectDetectorListener = this
            )
            sceneDetector = detector
        }
        return detector
    }

    private fun releaseDetectors() {
        walkingDetector?.clearObjectDetector()
        walkingDetector = null
        sceneDetector?.clearObjectDetector()
        sceneDetector = null
    }

    private fun requestDescription(speak: Boolean) {
        if (speak) speakImmediate("Scanning")
        describeRequested = true
    }

    private fun initializeTTS() {
        val savedEngine = prefs.getString("tts_engine", null)
        try {
            tts = if (savedEngine != null) TextToSpeech(this, this, savedEngine) else TextToSpeech(this, this)
        } catch (e: Exception) { tts = TextToSpeech(this, this) }
    }
    
    private fun showSettingsDialog() {
        val options = arrayOf("Change Voice Engine", "Change Speech Rate", "Change Volume")
        AlertDialog.Builder(this).setTitle("Settings").setItems(options) { _, which ->
            when (which) {
                0 -> showEngineSelectionDialog()
                1 -> showSpeedSelectionDialog()
                2 -> showVolumeSelectionDialog()
            }
        }.show()
    }
    
    private fun showAboutDialog() {
        AlertDialog.Builder(this)
            .setTitle("About OpenSight")
            .setMessage(dedicationText + "\n\n" + sendingStatusText())
            .setPositiveButton("Close") { _, _ -> }
            .setNeutralButton("Read status") { _, _ -> announce(sendingStatusText()) }
            .show()
    }

    private fun showEngineSelectionDialog() {
        val engines = tts.engines
        val engineNames = ArrayList<String>()
        val enginePackages = ArrayList<String>()
        for (engine in engines) { engineNames.add(engine.label); enginePackages.add(engine.name) }
        val espeakPackage = "com.dedzoc.ramees.tts.espeak"
        if (!enginePackages.contains(espeakPackage)) {
            try {
                packageManager.getPackageInfo(espeakPackage, 0)
                engineNames.add("eSpeak NG (Manual)")
                enginePackages.add(espeakPackage)
            } catch (e: Exception) {}
        }
        AlertDialog.Builder(this).setTitle("Voice Engine").setItems(engineNames.toTypedArray()) { _, which ->
            prefs.edit().putString("tts_engine", enginePackages[which]).apply()
            initializeTTS()
        }.show()
    }

    private fun showSpeedSelectionDialog() {
        val speeds = arrayOf("0.5x", "0.75x", "1.0x", "1.5x", "2.0x")
        val values = floatArrayOf(0.5f, 0.75f, 1.0f, 1.5f, 2.0f)
        AlertDialog.Builder(this).setTitle("Speed").setItems(speeds) { _, which ->
            prefs.edit().putFloat("tts_speed", values[which]).apply()
            tts.setSpeechRate(values[which])
            announce("Speed updated")
        }.show()
    }

    private fun showVolumeSelectionDialog() {
        val volumes = arrayOf("Low", "Medium", "High")
        val values = floatArrayOf(0.3f, 0.6f, 1.0f)
        AlertDialog.Builder(this).setTitle("Volume").setItems(volumes) { _, which ->
            prefs.edit().putFloat("tts_volume", values[which]).apply()
            announce("Volume updated")
        }.show()
    }

    private fun allPermissionsGranted() = REQUIRED_PERMISSIONS.all { ContextCompat.checkSelfPermission(baseContext, it) == PackageManager.PERMISSION_GRANTED }
    override fun onInit(status: Int) { if (status == TextToSpeech.SUCCESS) { tts.setSpeechRate(prefs.getFloat("tts_speed", 1.0f)) } }
    
    override fun onResults(
        results: List<ObjectDetectorHelper.DetectedObject>,
        inferenceTime: Long,
        imageHeight: Int,
        imageWidth: Int
    ) {
        if (pendingDescribe) {
            pendingDescribe = false
            val description = describeScene(results, imageWidth, imageHeight)
            runOnUiThread { announce(description) }
            return
        }

        if (!isWalkingMode) return

        val now = System.currentTimeMillis()
        updateTracking(results, imageWidth, imageHeight, now)

        val confirmed = confirmedObjects(now)
        if (confirmed.isEmpty()) {
            return
        }

        val nearest = confirmed[0]
        val urgent = nearest.zone == ZONE_FRONT && nearest.distance <= URGENT_DISTANCE_METRES

        val message = buildWalkingMessage(confirmed)
        val changed = message != lastWalkingMessage
        val dueForRepeat = now - lastSpokenTime >= REPEAT_INTERVAL_MS

        if (!changed && !(urgent && dueForRepeat)) return
        if (now - lastSpokenTime < WALKING_SPEECH_INTERVAL_MS) return

        lastWalkingMessage = message
        lastSpokenTime = now

        if (urgent) {
            pulseAlert()
        }
        runOnUiThread { announce(message) }
    }

    private fun updateTracking(
        results: List<ObjectDetectorHelper.DetectedObject>,
        imageWidth: Int,
        imageHeight: Int,
        now: Long
    ) {
        for (detection in results) {
            if (detection.score < WALKING_MIN_SCORE) continue

            val centerX = (detection.left + detection.right) / 2f
            val zone = zoneFor(centerX, imageWidth)
            val distance = estimateDistance(detection.label, detection.left, detection.top, detection.right, detection.bottom, imageWidth, imageHeight)
            val key = detection.label + "|" + zone

            val existing = trackedObjects[key]
            if (existing == null) {
                trackedObjects[key] = TrackedObject(detection.label, zone, distance, 1, now)
            } else {
                existing.distance = distance
                existing.lastSeen = now
                if (existing.hits < MAX_TRACK_HITS) {
                    existing.hits = existing.hits + 1
                }
            }
        }

        val iterator = trackedObjects.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            if (now - entry.value.lastSeen > TRACK_EXPIRY_MS) {
                iterator.remove()
            }
        }
    }

    private fun confirmedObjects(now: Long): List<TrackedObject> {
        return trackedObjects.values
            .filter { it.hits >= MIN_TRACK_HITS && now - it.lastSeen <= TRACK_FRESH_MS }
            .sortedWith(compareBy<TrackedObject>({ if (it.zone == ZONE_FRONT) 0 else 1 }, { it.distance }))
    }

    private fun buildWalkingMessage(confirmed: List<TrackedObject>): String {
        val parts = ArrayList<String>()
        for (item in confirmed.take(MAX_ANNOUNCED_OBJECTS)) {
            parts.add(item.label + " " + item.zone + ", " + distancePhrase(item.distance))
        }
        return parts.joinToString(". ")
    }

    private fun describeScene(
        results: List<ObjectDetectorHelper.DetectedObject>,
        imageWidth: Int,
        imageHeight: Int
    ): String {
        val items = ArrayList<TrackedObject>()
        val seen = HashSet<String>()

        for (detection in results) {
            if (detection.score < DESCRIBE_MIN_SCORE) continue

            val centerX = (detection.left + detection.right) / 2f
            val zone = zoneFor(centerX, imageWidth)
            if (!seen.add(detection.label + zone)) continue

            val distance = estimateDistance(detection.label, detection.left, detection.top, detection.right, detection.bottom, imageWidth, imageHeight)
            items.add(TrackedObject(detection.label, zone, distance, 1, 0L))
        }

        if (items.isEmpty()) return "Nothing detected"

        items.sortWith(compareBy<TrackedObject>({ if (it.zone == ZONE_FRONT) 0 else 1 }, { it.distance }))

        val parts = ArrayList<String>()
        for (item in items) {
            parts.add(item.label + " " + item.zone + ", " + distancePhrase(item.distance))
        }
        return parts.joinToString(". ")
    }

    private fun zoneFor(centerX: Float, imageWidth: Int): String {
        return when {
            centerX < imageWidth / 3f -> ZONE_LEFT
            centerX > imageWidth * 2f / 3f -> ZONE_RIGHT
            else -> ZONE_FRONT
        }
    }

    private fun estimateDistance(
        label: String,
        boxLeft: Float,
        boxTop: Float,
        boxRight: Float,
        boxBottom: Float,
        imageWidth: Int,
        imageHeight: Int
    ): Float {
        val boxHeight = boxBottom - boxTop
        val boxWidth = boxRight - boxLeft
        if (boxHeight <= 1f || boxWidth <= 1f) return UNKNOWN_DISTANCE
        if (imageWidth <= 0 || imageHeight <= 0) return UNKNOWN_DISTANCE

        val fillRatio = (boxWidth * boxHeight) / (imageWidth.toFloat() * imageHeight.toFloat())
        if (fillRatio >= VERY_CLOSE_FILL_RATIO) {
            return CLOSE_FALLBACK_DISTANCE
        }

        val verticalMargin = imageHeight * EDGE_MARGIN_RATIO
        val horizontalMargin = imageWidth * EDGE_MARGIN_RATIO
        val clippedVertically = boxTop <= verticalMargin || boxBottom >= imageHeight - verticalMargin
        val clippedHorizontally = boxLeft <= horizontalMargin || boxRight >= imageWidth - horizontalMargin

        if (clippedVertically && clippedHorizontally) {
            return CLOSE_FALLBACK_DISTANCE
        }

        val longestSide = if (imageWidth > imageHeight) imageWidth else imageHeight
        val focalPixels = FOCAL_FACTOR * longestSide

        val distance = if (clippedVertically) {
            realWorldWidth(label) * focalPixels / boxWidth
        } else {
            realWorldHeight(label) * focalPixels / boxHeight
        }

        if (distance < MIN_VALID_DISTANCE || distance > MAX_VALID_DISTANCE) {
            return UNKNOWN_DISTANCE
        }
        return distance
    }

    private fun realWorldWidth(label: String): Float {
        return when (label.lowercase(Locale.US)) {
            "person" -> 0.45f
            "bicycle" -> 0.60f
            "motorcycle" -> 0.75f
            "car" -> 1.80f
            "bus" -> 2.50f
            "truck" -> 2.40f
            "train" -> 3.00f
            "dog" -> 0.35f
            "cat" -> 0.20f
            "cow" -> 0.60f
            "horse" -> 0.60f
            "bird" -> 0.20f
            "chair" -> 0.50f
            "bench" -> 1.50f
            "couch" -> 1.90f
            "bed" -> 1.50f
            "dining table" -> 1.20f
            "toilet" -> 0.40f
            "tv" -> 1.00f
            "laptop" -> 0.35f
            "keyboard" -> 0.44f
            "mouse" -> 0.06f
            "cell phone" -> 0.08f
            "book" -> 0.15f
            "remote" -> 0.05f
            "refrigerator" -> 0.70f
            "oven" -> 0.60f
            "sink" -> 0.60f
            "microwave" -> 0.50f
            "potted plant" -> 0.40f
            "backpack" -> 0.35f
            "suitcase" -> 0.45f
            "umbrella" -> 1.00f
            "traffic light" -> 0.30f
            "stop sign" -> 0.75f
            "fire hydrant" -> 0.40f
            "parking meter" -> 0.20f
            "bottle" -> 0.08f
            "cup" -> 0.09f
            else -> DEFAULT_OBJECT_WIDTH
        }
    }

    private fun realWorldHeight(label: String): Float {
        return when (label.lowercase(Locale.US)) {
            "person" -> 1.65f
            "bicycle" -> 1.05f
            "motorcycle" -> 1.15f
            "car" -> 1.45f
            "bus" -> 3.10f
            "truck" -> 2.90f
            "train" -> 3.50f
            "dog" -> 0.50f
            "cat" -> 0.30f
            "cow" -> 1.40f
            "horse" -> 1.60f
            "bird" -> 0.25f
            "chair" -> 0.90f
            "bench" -> 0.85f
            "couch" -> 0.80f
            "bed" -> 0.60f
            "dining table" -> 0.75f
            "toilet" -> 0.75f
            "tv" -> 0.55f
            "laptop" -> 0.25f
            "refrigerator" -> 1.70f
            "oven" -> 0.85f
            "sink" -> 0.85f
            "potted plant" -> 0.55f
            "backpack" -> 0.45f
            "suitcase" -> 0.60f
            "umbrella" -> 0.90f
            "traffic light" -> 0.90f
            "stop sign" -> 0.75f
            "fire hydrant" -> 0.75f
            "parking meter" -> 1.20f
            "bottle" -> 0.25f
            "cup" -> 0.12f
            else -> DEFAULT_OBJECT_HEIGHT
        }
    }

    private fun distancePhrase(distance: Float): String {
        if (distance <= 0f) return "distance unknown"
        if (distance <= URGENT_DISTANCE_METRES) return "very close"
        val metres = distance.roundToInt()
        if (metres <= 1) return "one metre"
        return metres.toString() + " metres"
    }

    private fun pulseAlert() {
        val device = vibrator ?: return
        if (!device.hasVibrator()) return
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                device.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 90, 70, 90), -1))
            } else {
                @Suppress("DEPRECATION")
                device.vibrate(longArrayOf(0, 90, 70, 90), -1)
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    private class TrackedObject(
        val label: String,
        val zone: String,
        var distance: Float,
        var hits: Int,
        var lastSeen: Long
    )

    override fun onError(error: String) {}
    
    override fun onDestroy() { 
        super.onDestroy()
        stopAllModes()
        stopCenterVibration()
        try {
            cameraExecutor.execute { releaseDetectors() }
        } catch (e: Exception) {
            e.printStackTrace()
        }
        cameraExecutor.shutdown() 
        if (::uploadExecutor.isInitialized) { uploadExecutor.shutdown() } 
        if (::tts.isInitialized) { tts.stop(); tts.shutdown() } 
    }
    private val requestPermissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { if (allPermissionsGranted()) startCamera() else finish() }

    private val requestStoragePermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) {
            announce("Storage allowed. Press Collect Training Photos again")
        } else {
            announce("Storage permission denied")
        }
    }
    companion object {
        private val REQUIRED_PERMISSIONS = arrayOf(Manifest.permission.CAMERA)
        private const val USE_CAMERA_PREVIEW = false
        private const val JPEG_QUALITY = 92
        private const val PIXELATE_SIZE = 6
        private const val UPLOAD_GAP_MS = 300L
        private const val UPLOAD_ATTEMPTS = 3
        private const val DEFAULT_RETRY_SECONDS = 5
        private const val MAX_RETRY_SECONDS = 60
        private const val COLLECT_ANNOUNCE_EVERY = 10
        private const val AUTO_TORCH_ON_BRIGHTNESS = 55f
        private const val AUTO_TORCH_OFF_BRIGHTNESS = 110f
        private const val BRIGHTNESS_SAMPLE_ROWS = 12
        private const val EDGE_MARGIN_RATIO = 0.02f
        private const val VERY_CLOSE_FILL_RATIO = 0.55f
        private const val CLOSE_FALLBACK_DISTANCE = 0.8f
        private const val ZONE_LEFT = "on the left"
        private const val ZONE_RIGHT = "on the right"
        private const val ZONE_FRONT = "in front"
        private const val WALKING_MIN_SCORE = 0.45f
        private const val DESCRIBE_MIN_SCORE = 0.35f
        private const val MIN_TRACK_HITS = 2
        private const val MAX_TRACK_HITS = 5
        private const val TRACK_EXPIRY_MS = 1600L
        private const val TRACK_FRESH_MS = 900L
        private const val MAX_ANNOUNCED_OBJECTS = 2
        private const val WALKING_SPEECH_INTERVAL_MS = 1200L
        private const val REPEAT_INTERVAL_MS = 2500L
        private const val URGENT_DISTANCE_METRES = 1.5f
        private const val FOCAL_FACTOR = 0.71f
        private const val DEFAULT_OBJECT_HEIGHT = 0.80f
        private const val DEFAULT_OBJECT_WIDTH = 0.50f
        private const val MIN_VALID_DISTANCE = 0.3f
        private const val MAX_VALID_DISTANCE = 25.0f
        private const val UNKNOWN_DISTANCE = 0f
        private const val MIN_FACE_WIDTH_RATIO = 0.22f
        private const val MIN_EYE_OPEN = 0.4f
        private const val MAX_ROLL_DEGREES = 18f
        private const val MAX_PITCH_DEGREES = 18f
        private const val MIN_BRIGHTNESS = 45f
        private const val MAX_BRIGHTNESS = 228f
        private const val MIN_SHARPNESS = 40f
        private const val COMMAND_READY = "ready"
        private const val COMMAND_NO_FACE = "noface"
        private const val CENTER_ENTER_RATIO = 0.15f
        private const val CENTER_EXIT_RATIO = 0.24f
        private const val FACE_SIZE_SLACK = 0.05f
        private const val YAW_SLACK = 6f
        private const val GUIDANCE_STABLE_MS = 400L
        private const val GUIDANCE_MIN_GAP_MS = 1700L
        private const val GUIDANCE_REPEAT_MS = 4000L
        private const val GUIDANCE_MAX_WAIT_MS = 4000L
        private const val HOLD_TO_CAPTURE_MS = 900L
        private const val AUTO_ACTION_COOLDOWN_MS = 2500L
        private const val IDENTIFY_REPEAT_MS = 8000L
        private const val EYE_SEPARATION_METRES = 0.063f
        private const val MIN_FACE_DISTANCE = 0.15f
        private const val MAX_FACE_DISTANCE = 6.0f
        private const val FRONTAL_YAW_LIMIT = 12f
        private const val MIN_SIDE_YAW = 15f
        private const val MAX_SIDE_YAW = 40f
        private const val MAX_FACE_WIDTH_RATIO = 0.85f
        private const val TARGET_LEFT_EYE_X = 38.29f
        private const val TARGET_LEFT_EYE_Y = 51.69f
        private const val TARGET_RIGHT_EYE_X = 73.53f
        private const val TARGET_RIGHT_EYE_Y = 51.50f
    }
}