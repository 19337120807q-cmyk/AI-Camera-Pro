package com.aicamera.pro

import android.Manifest
import android.content.ContentValues
import android.content.pm.PackageManager
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.content.res.Configuration
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.view.Gravity
import android.view.MotionEvent
import android.view.Surface
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.Camera
import androidx.camera.camera2.interop.Camera2Interop
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.os.SystemClock
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.label.ImageLabeling
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetector
import com.google.mlkit.vision.face.FaceDetectorOptions
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.label.defaults.ImageLabelerOptions
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

class MainActivity : ComponentActivity() {
    private lateinit var previewView: PreviewView
    private lateinit var status: TextView
    private lateinit var previewFrame: FrameLayout
    private lateinit var zoomValue: TextView
    private lateinit var exposureValue: TextView
    private lateinit var proPanel: LinearLayout
    private lateinit var levelHint: TextView
    private lateinit var telemetry: TextView
    private lateinit var sensorManager: SensorManager
    private var rotationSensor: Sensor? = null
    private var imageCapture: ImageCapture? = null
    private var camera: Camera? = null
    private var lensFacing = CameraSelector.LENS_FACING_BACK
    private var gridVisible = true
    private var flashEnabled = false
    private var timerSeconds = 0
    private var exposureMin = 0
    private var exposureMax = 0
    private var currentZoomMin = 1f
    private var currentZoomMax = 1f
    private var lastAutoExposureUpdate = 0L
    private var currentAutoEv = 0
    private var latestMeanLuma = -1
    private var latestCenterLuma = -1
    private var latestHighlightClip = 0
    private var latestP10 = -1
    private var latestP90 = -1
    private var autoExposureHoldUntil = 0L
    private var lastTelemetryUpdate = 0L
    private val handler = Handler(Looper.getMainLooper())
    private val analysisExecutor: ExecutorService = Executors.newSingleThreadExecutor()
    private val labeler by lazy { ImageLabeling.getClient(ImageLabelerOptions.DEFAULT_OPTIONS) }
    private val faceDetector: FaceDetector by lazy {
        FaceDetection.getClient(FaceDetectorOptions.Builder()
            .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_FAST)
            .setLandmarkMode(FaceDetectorOptions.LANDMARK_MODE_NONE)
            .setClassificationMode(FaceDetectorOptions.CLASSIFICATION_MODE_NONE)
            .build())
    }
    @Volatile private var detectedFaceCount = 0
    @Volatile private var faceGuideText = ""

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) startCamera()
        else status.text = "需要相机权限才能使用相机"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        sensorManager = getSystemService(SENSOR_SERVICE) as SensorManager
        rotationSensor = sensorManager.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
        buildInterface()
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA)
            == PackageManager.PERMISSION_GRANTED) startCamera()
        else permissionLauncher.launch(Manifest.permission.CAMERA)
    }

    private fun buildInterface() {
        val cfg = resources.configuration
        val landscape = cfg.orientation == Configuration.ORIENTATION_LANDSCAPE ||
            resources.displayMetrics.widthPixels > resources.displayMetrics.heightPixels
        val root = LinearLayout(this).apply {
            orientation = if (landscape) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
            setBackgroundColor(0xFF05070D.toInt())
            setPadding(dp(8), dp(6), dp(8), dp(8))
        }
        val heading = TextView(this).apply {
            text = "AI CAMERA PRO"
            textSize = 18f
            letterSpacing = 0.12f
            setTextColor(0xFFF7F8FC.toInt())
            gravity = Gravity.CENTER
            setPadding(dp(4), dp(6), dp(4), dp(2))
        }
        status = TextView(this).apply {
            text = "正在识别画面…"
            textSize = 11f
            setTextColor(0xFFB7C1D1.toInt())
            gravity = Gravity.CENTER
            setPadding(dp(4), dp(2), dp(4), dp(4))
            maxLines = 1
        }
        previewView = PreviewView(this).apply {
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
            scaleType = PreviewView.ScaleType.FILL_CENTER
        }
        previewFrame = FrameLayout(this).apply {
            addView(previewView, FrameLayout.LayoutParams(-1, -1))
            addView(GridOverlay(this@MainActivity), FrameLayout.LayoutParams(-1, -1))
            setOnTouchListener { _, event ->
                if (event.action == MotionEvent.ACTION_UP) focusAt(event.x, event.y)
                true
            }
        }
        val controls = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(if (landscape) dp(10) else 0, dp(2), if (landscape) dp(10) else 0, 0)
        }
        controls.addView(heading)
        controls.addView(status)
        val aiPill = TextView(this).apply {
            text = "✦  AI 自动"
            textSize = 12f
            setTextColor(0xFF9EF0D9.toInt())
            gravity = Gravity.CENTER
            setPadding(dp(12), dp(8), dp(12), dp(8))
            background = rounded(0xFF102B2A.toInt(), 24)
        }
        controls.addView(aiPill, LinearLayout.LayoutParams(-1, -2).apply {
            setMargins(0, dp(4), 0, dp(4))
        })
        levelHint = TextView(this).apply {
            text = "水平仪 · 校准中"
            textSize = 11f
            setTextColor(0xFFFFD27A.toInt())
            gravity = Gravity.CENTER
            setPadding(dp(4), dp(4), dp(4), dp(4))
            maxLines = 1
        }
        controls.addView(levelHint)
        telemetry = TextView(this).apply {
            text = "AE 自动 · AF 自动 · AWB 自动"
            textSize = 10f
            setTextColor(0xFFDCE5F3.toInt())
            gravity = Gravity.CENTER
            setPadding(dp(6), dp(7), dp(6), dp(7))
            background = rounded(0xFF151D2A.toInt(), 12)
            maxLines = 3
        }
        controls.addView(telemetry, LinearLayout.LayoutParams(-1, -2).apply {
            setMargins(0, dp(3), 0, dp(6))
        })

        val quick = LinearLayout(this).apply {
            gravity = Gravity.CENTER
            orientation = LinearLayout.HORIZONTAL
        }
        val quickButtons = listOf(
            Triple("⟳", "镜头", {
                lensFacing = if (lensFacing == CameraSelector.LENS_FACING_BACK)
                    CameraSelector.LENS_FACING_FRONT else CameraSelector.LENS_FACING_BACK
                startCamera()
            }),
            Triple("ϟ", "闪光", {
                flashEnabled = !flashEnabled
                imageCapture?.flashMode = if (flashEnabled) ImageCapture.FLASH_MODE_ON else ImageCapture.FLASH_MODE_OFF
            }),
            Triple("▦", "网格", {
                gridVisible = !gridVisible
                previewFrame.getChildAt(1).visibility = if (gridVisible) View.VISIBLE else View.GONE
            }),
            Triple("◷", "定时", {
                timerSeconds = when (timerSeconds) { 0 -> 3; 3 -> 10; else -> 0 }
            })
        )
        quickButtons.forEach { (symbol, label, action) ->
            val item = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
            }
            val b = makeButton(symbol) { action() }.apply {
                textSize = if (landscape) 17f else 20f
                background = rounded(0xFF202A39.toInt(), 28)
            }
            item.addView(b, if (landscape)
                LinearLayout.LayoutParams(dp(36), dp(36))
            else LinearLayout.LayoutParams(dp(54), dp(42)))
            val t = TextView(this).apply {
                text = if (label == "定时" && timerSeconds > 0) "${timerSeconds}s" else label
                textSize = 9f
                setTextColor(0xFFD8DFEA.toInt())
                gravity = Gravity.CENTER
            }
            item.addView(t, LinearLayout.LayoutParams(if (landscape) dp(46) else -1, dp(if (landscape) 14 else 18)))
            quick.addView(item, if (landscape)
                LinearLayout.LayoutParams(0, dp(52), 1f)
            else LinearLayout.LayoutParams(0, dp(62), 1f))
        }
        controls.addView(quick)

        proPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(0xFF151D2A.toInt(), 14)
            setPadding(dp(10), dp(6), dp(10), dp(6))
            visibility = View.GONE
        }
        zoomValue = smallLabel("变焦 1.0x")
        val zoomRow = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        zoomRow.addView(zoomValue)
        val zoomSeek = SeekBar(this).apply {
            max = 100
            setOnSeekBarChangeListener(simpleSeek { value ->
                val ratio = currentZoomMin + (currentZoomMax - currentZoomMin) * value / 100f
                camera?.cameraControl?.setZoomRatio(ratio)
                zoomValue.text = "变焦 ${"%.1f".format(ratio)}x"
            })
        }
        zoomRow.addView(zoomSeek, LinearLayout.LayoutParams(0, dp(38), 1f))
        proPanel.addView(zoomRow)
        exposureValue = smallLabel("曝光 0")
        val exposureRow = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        exposureRow.addView(exposureValue)
        val exposureSeek = SeekBar(this).apply {
            max = 20
            progress = 10
            setOnSeekBarChangeListener(simpleSeek { value ->
                val index = (exposureMin + (exposureMax - exposureMin) * value / 20f).roundToInt()
                currentAutoEv = index
                autoExposureHoldUntil = SystemClock.elapsedRealtime() + 8_000L
                camera?.cameraControl?.setExposureCompensationIndex(index)
                exposureValue.text = "曝光 ${if (index > 0) "+" else ""}$index · 暂停自动微调"
            })
        }
        exposureRow.addView(exposureSeek, LinearLayout.LayoutParams(0, dp(38), 1f))
        proPanel.addView(exposureRow)

        controls.addView(makeButton("⚙  专业参数") {
            proPanel.visibility = if (proPanel.visibility == View.VISIBLE) View.GONE else View.VISIBLE
        }, LinearLayout.LayoutParams(-1, dp(40)).apply { setMargins(0, dp(4), 0, dp(4)) })
        controls.addView(proPanel)

        val shutter = Button(this).apply {
            text = "●"
            textSize = 30f
            isAllCaps = false
            setTextColor(0xFFFFFFFF.toInt())
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(0xFFF7F8FC.toInt())
                setStroke(dp(5), 0xFF8995A8.toInt())
            }
            setOnClickListener { takePhoto() }
            stateListAnimator = null
            contentDescription = "拍照"
        }
        controls.addView(shutter, LinearLayout.LayoutParams(dp(if (landscape) 68 else 76), dp(if (landscape) 68 else 76)).apply {
            gravity = Gravity.CENTER
            setMargins(0, dp(6), 0, dp(2))
        })
        if (landscape) {
            root.addView(previewFrame, LinearLayout.LayoutParams(0, -1, 1f))
            val controlScroll = ScrollView(this).apply {
                isFillViewport = true
                isVerticalScrollBarEnabled = false
                addView(controls, FrameLayout.LayoutParams(-1, -2))
            }
            root.addView(controlScroll, LinearLayout.LayoutParams(dp(196), -1))
        } else {
            root.addView(previewFrame, LinearLayout.LayoutParams(-1, 0, 1f))
            root.addView(controls, LinearLayout.LayoutParams(-1, -2))
        }
        setContentView(root)
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).roundToInt()

    private fun weighted() = LinearLayout.LayoutParams(0, 46, 1f).apply {
        setMargins(2, 4, 2, 4)
    }

    private fun makeButton(label: String, action: (View) -> Unit): Button =
        Button(this).apply {
            text = label
            textSize = 12f
            isAllCaps = false
            setTextColor(0xFFF2F6FF.toInt())
            setPadding(8, 0, 8, 0)
            background = rounded(0xFF24334A.toInt(), 16)
            stateListAnimator = null
            setOnClickListener(action)
        }

    private fun rounded(color: Int, radius: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = radius * resources.displayMetrics.density
        setStroke((1 * resources.displayMetrics.density).toInt().coerceAtLeast(1), 0xFF34445D.toInt())
    }

    private fun smallLabel(value: String) = TextView(this).apply {
        text = value
        textSize = 12f
        setTextColor(0xFFFFFFFF.toInt())
        minWidth = 76
    }

    private fun simpleSeek(action: (Int) -> Unit) = object : SeekBar.OnSeekBarChangeListener {
        override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
            if (fromUser) action(progress)
        }
        override fun onStartTrackingTouch(seekBar: SeekBar?) {}
        override fun onStopTrackingTouch(seekBar: SeekBar?) {}
    }

    private fun startCamera() {
        val providerFuture = ProcessCameraProvider.getInstance(this)
        providerFuture.addListener({
            try {
                val provider = providerFuture.get()
                val selector = CameraSelector.Builder().requireLensFacing(lensFacing).build()
                val previewBuilder = Preview.Builder()
                Camera2Interop.Extender(previewBuilder)
                    .setCaptureRequestOption(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
                    .setCaptureRequestOption(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
                    .setCaptureRequestOption(CaptureRequest.CONTROL_AWB_MODE, CaptureRequest.CONTROL_AWB_MODE_AUTO)
                    .setSessionCaptureCallback(object : CameraCaptureSession.CaptureCallback() {
                        override fun onCaptureCompleted(
                            session: CameraCaptureSession,
                            request: CaptureRequest,
                            result: android.hardware.camera2.TotalCaptureResult
                        ) {
                            val now = SystemClock.elapsedRealtime()
                            if (now - lastTelemetryUpdate < 500L) return
                            lastTelemetryUpdate = now
                            val iso = result.get(CaptureResult.SENSOR_SENSITIVITY)
                            val exposureNs = result.get(CaptureResult.SENSOR_EXPOSURE_TIME)
                            val ae = result.get(CaptureResult.CONTROL_AE_STATE)
                            val af = result.get(CaptureResult.CONTROL_AF_STATE)
                            val awb = result.get(CaptureResult.CONTROL_AWB_STATE)
                            runOnUiThread {
                                if (::telemetry.isInitialized) {
                                    val shutter = exposureNs?.let { ns ->
                                        val seconds = ns / 1_000_000_000.0
                                        if (seconds > 0) "1/${(1.0 / seconds).roundToInt().coerceAtLeast(1)}s" else "—"
                                    } ?: "—"
                                    val exposureMode = if (SystemClock.elapsedRealtime() < autoExposureHoldUntil) "手动微调" else "自动反馈"
                                    telemetry.text = "$exposureMode · EV ${if (currentAutoEv > 0) "+" else ""}$currentAutoEv\n亮度均值 $latestMeanLuma · 中心 $latestCenterLuma · P10/P90 $latestP10/$latestP90 · 高光 $latestHighlightClip%\nISO ${iso ?: "—"} · 快门 $shutter · AE ${ae ?: "—"} / AF ${af ?: "—"} / AWB ${awb ?: "—"}"
                                }
                            }
                        }
                    })
                val preview = previewBuilder.build().also {
                    it.setSurfaceProvider(previewView.surfaceProvider)
                }
                val captureBuilder = ImageCapture.Builder()
                    .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                    .setFlashMode(if (flashEnabled) ImageCapture.FLASH_MODE_ON else ImageCapture.FLASH_MODE_OFF)
                Camera2Interop.Extender(captureBuilder)
                    .setCaptureRequestOption(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
                    .setCaptureRequestOption(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
                    .setCaptureRequestOption(CaptureRequest.CONTROL_AWB_MODE, CaptureRequest.CONTROL_AWB_MODE_AUTO)
                imageCapture = captureBuilder.build()
                val analysis = ImageAnalysis.Builder()
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .build()
                analysis.setAnalyzer(analysisExecutor) { image -> analyzeFrame(image) }
                provider.unbindAll()
                camera = provider.bindToLifecycle(this, selector, preview, imageCapture, analysis)
                val zoom = camera!!.cameraInfo.zoomState.value
                if (zoom != null) {
                    currentZoomMin = zoom.minZoomRatio
                    currentZoomMax = zoom.maxZoomRatio.coerceAtMost(10f)
                }
                val exposureState = camera!!.cameraInfo.exposureState
                val range = exposureState.exposureCompensationRange
                exposureMin = range.lower
                exposureMax = range.upper
                currentAutoEv = exposureState.exposureCompensationIndex
                autoExposureHoldUntil = 0L
                flashEnabled = flashEnabled && camera!!.cameraInfo.hasFlashUnit()
                status.text = if (lensFacing == CameraSelector.LENS_FACING_BACK)
                    "后置镜头 · 自动曝光/对焦/白平衡"
                else "前置镜头 · 自动曝光/对焦/白平衡"
                telemetry.text = "AE：自动测光\nAF：连续自动对焦 · AWB：自动白平衡\nISO / 快门：CameraX 当前未开放可靠实时读取"
            } catch (e: Exception) {
                status.text = "相机启动失败：${e.localizedMessage ?: "未知错误"}"
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun analyzeFrame(proxy: ImageProxy) {
        val mediaImage = proxy.image
        if (mediaImage == null) {
            proxy.close()
            return
        }
        // Sample the Y plane to estimate preview brightness for closed-loop exposure compensation.
        try {
            val plane = proxy.planes[0]
            val buffer = plane.buffer
            val rowStride = plane.rowStride
            val pixelStride = plane.pixelStride
            val width = proxy.width
            val height = proxy.height
            var sum = 0L
            var centerSum = 0L
            var centerCount = 0
            var clipped = 0
            var count = 0
            val histogram = IntArray(16)
            val stepX = (width / 48).coerceAtLeast(1)
            val stepY = (height / 48).coerceAtLeast(1)
            var y = 0
            while (y < height) {
                var x = 0
                while (x < width) {
                    val index = y * rowStride + x * pixelStride
                    if (index < buffer.limit()) {
                        val pixel = buffer.get(index).toInt() and 0xFF
                        sum += pixel
                        if (x in (width / 4)..(width * 3 / 4) && y in (height / 4)..(height * 3 / 4)) {
                            centerSum += pixel
                            centerCount++
                        }
                        if (pixel >= 248) clipped++
                        histogram[(pixel / 16).coerceIn(0, 15)]++
                        count++
                    }
                    x += stepX
                }
                y += stepY
            }
            if (count > 0) {
                val mean = (sum / count).toInt()
                latestMeanLuma = mean
                latestCenterLuma = if (centerCount > 0) (centerSum / centerCount).toInt() else mean
                latestHighlightClip = clipped * 100 / count
                var cumulative = 0
                var p10 = -1
                var p90 = 255
                for (bin in histogram.indices) {
                    cumulative += histogram[bin]
                    if (cumulative >= (count * 10 / 100).coerceAtLeast(1) && p10 < 0) p10 = bin * 16
                    if (cumulative >= (count * 90 / 100).coerceAtLeast(1)) {
                        p90 = bin * 16 + 15
                        break
                    }
                }
                latestP10 = p10.coerceAtLeast(0)
                latestP90 = p90
                val now = SystemClock.elapsedRealtime()
                if (now >= autoExposureHoldUntil && now - lastAutoExposureUpdate > 1400L &&
                    camera != null && exposureMax > exposureMin) {
                    val subjectLuma = if (detectedFaceCount > 0) latestCenterLuma else mean
                    val next = when {
                        latestHighlightClip >= 5 || p90 >= 246 -> (currentAutoEv - 1).coerceAtLeast(exposureMin)
                        subjectLuma < if (detectedFaceCount > 0) 92 else 88 -> (currentAutoEv + 1).coerceAtMost(exposureMax)
                        subjectLuma > if (detectedFaceCount > 0) 172 else 166 -> (currentAutoEv - 1).coerceAtLeast(exposureMin)
                        else -> currentAutoEv
                    }
                    if (next != currentAutoEv) {
                        currentAutoEv = next
                        lastAutoExposureUpdate = now
                        camera?.cameraControl?.setExposureCompensationIndex(next)
                    }
                }
            }
        } catch (_: Exception) {
            // Some camera implementations expose non-standard image plane layouts.
        }
        val input = InputImage.fromMediaImage(mediaImage, proxy.imageInfo.rotationDegrees)
        val labelTask = labeler.process(input)
        val faceTask = faceDetector.process(input)
        labelTask.addOnSuccessListener { labels ->
            val best = labels.maxByOrNull { it.confidence }
            if (best != null && best.confidence >= 0.55f) {
                runOnUiThread {
                    if (detectedFaceCount > 0) {
                        status.text = "人像优先 · 检测到 ${detectedFaceCount} 张人脸 · ${best.text}"
                    } else {
                        status.text = "画面主体：${best.text} · ${(best.confidence * 100).roundToInt()}%"
                    }
                }
            }
        }
        faceTask.addOnSuccessListener { faces ->
            detectedFaceCount = faces.size
            val largest = faces.maxByOrNull { it.boundingBox.width() * it.boundingBox.height() }
            faceGuideText = if (largest == null) {
                ""
            } else {
                val box = largest.boundingBox
                val centerX = (box.centerX().toFloat() / proxy.width).coerceIn(0f, 1f)
                val centerY = (box.centerY().toFloat() / proxy.height).coerceIn(0f, 1f)
                val horizontal = when {
                    centerX < 0.38f -> "主体偏左"
                    centerX > 0.62f -> "主体偏右"
                    else -> "主体居中"
                }
                val vertical = when {
                    centerY < 0.32f -> "上方留白较少"
                    centerY > 0.72f -> "主体偏低"
                    else -> "垂直位置合适"
                }
                "$horizontal · $vertical"
            }
            if (faces.isNotEmpty()) {
                runOnUiThread {
                    status.text = "人像优先 · ${faces.size} 张人脸 · $faceGuideText"
                }
            }
        }
        Tasks.whenAllComplete(labelTask, faceTask).addOnCompleteListener {
            proxy.close()
        }
    }

    private fun focusAt(x: Float, y: Float) {
        val activeCamera = camera ?: return
        val point = previewView.meteringPointFactory.createPoint(x, y)
        val action = FocusMeteringAction.Builder(point)
            .setAutoCancelDuration(3, TimeUnit.SECONDS)
            .build()
        activeCamera.cameraControl.startFocusAndMetering(action)
    }

    private fun takePhoto() {
        val capture = imageCapture ?: run {
            Toast.makeText(this, "相机尚未准备好", Toast.LENGTH_SHORT).show()
            return
        }
        if (timerSeconds > 0) {
            val seconds = timerSeconds
            status.text = "${seconds} 秒后拍摄…"
            handler.postDelayed({ savePhoto(capture) }, seconds * 1000L)
        } else savePhoto(capture)
    }

    private fun savePhoto(capture: ImageCapture) {
        val name = "AICamera_${System.currentTimeMillis()}"
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "$name.jpg")
            put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
            put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/AI Camera Pro")
        }
        val output = ImageCapture.OutputFileOptions.Builder(
            contentResolver, MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values
        ).build()
        capture.takePicture(output, ContextCompat.getMainExecutor(this),
            object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(result: ImageCapture.OutputFileResults) {
                    Toast.makeText(this@MainActivity, "照片已保存到相册", Toast.LENGTH_SHORT).show()
                }
                override fun onError(exception: ImageCaptureException) {
                    Toast.makeText(this@MainActivity, "拍照失败：${exception.message}", Toast.LENGTH_LONG).show()
                }
            })
    }

    override fun onResume() {
        super.onResume()
        rotationSensor?.let { sensorManager.registerListener(levelListener, it, SensorManager.SENSOR_DELAY_UI) }
    }

    override fun onPause() {
        sensorManager.unregisterListener(levelListener)
        super.onPause()
    }

    private val levelListener = object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent) {
            val deviceMatrix = FloatArray(9)
            SensorManager.getRotationMatrixFromVector(deviceMatrix, event.values)
            val displayMatrix = FloatArray(9)
            val axes = when (display?.rotation ?: Surface.ROTATION_0) {
                Surface.ROTATION_90 -> Pair(SensorManager.AXIS_Y, SensorManager.AXIS_MINUS_X)
                Surface.ROTATION_180 -> Pair(SensorManager.AXIS_MINUS_X, SensorManager.AXIS_MINUS_Y)
                Surface.ROTATION_270 -> Pair(SensorManager.AXIS_MINUS_Y, SensorManager.AXIS_X)
                else -> Pair(SensorManager.AXIS_X, SensorManager.AXIS_Y)
            }
            SensorManager.remapCoordinateSystem(deviceMatrix, axes.first, axes.second, displayMatrix)
            val orientation = FloatArray(3)
            SensorManager.getOrientation(displayMatrix, orientation)
            val angle = Math.toDegrees(orientation[2].toDouble()).toFloat()
            val normalized = ((angle + 180f) % 360f) - 180f
            if (::levelHint.isInitialized) {
                levelHint.text = when {
                    kotlin.math.abs(normalized) <= 1.5f -> "水平仪：已对齐 ✓"
                    normalized > 0 -> "水平仪：向左微调 " + "%.1f".format(kotlin.math.abs(normalized)) + "°"
                    else -> "水平仪：向右微调 " + "%.1f".format(kotlin.math.abs(normalized)) + "°"
                }
                levelHint.setTextColor(if (kotlin.math.abs(normalized) <= 1.5f) 0xFF65DDBB.toInt() else 0xFFFFC66D.toInt())
            }
        }
        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
    }

    override fun onDestroy() {
        super.onDestroy()
        handler.removeCallbacksAndMessages(null)
        analysisExecutor.shutdown()
        labeler.close()
        faceDetector.close()
    }

    private class GridOverlay(context: android.content.Context) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0x99FFFFFF.toInt()
            strokeWidth = 1.5f
            style = Paint.Style.STROKE
        }
        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val thirdW = width / 3f
            val thirdH = height / 3f
            canvas.drawLine(thirdW, 0f, thirdW, height.toFloat(), paint)
            canvas.drawLine(thirdW * 2, 0f, thirdW * 2, height.toFloat(), paint)
            canvas.drawLine(0f, thirdH, width.toFloat(), thirdH, paint)
            canvas.drawLine(0f, thirdH * 2, width.toFloat(), thirdH * 2, paint)
        }
    }
}
