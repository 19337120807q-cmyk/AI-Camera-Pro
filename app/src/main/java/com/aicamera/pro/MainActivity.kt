package com.aicamera.pro

import android.Manifest
import android.content.ContentValues
import android.content.pm.PackageManager
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.Camera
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
    private val handler = Handler(Looper.getMainLooper())
    private val analysisExecutor: ExecutorService = Executors.newSingleThreadExecutor()
    private val labeler by lazy { ImageLabeling.getClient(ImageLabelerOptions.DEFAULT_OPTIONS) }

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) startCamera()
        else status.text = "需要相机权限才能使用相机"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        buildInterface()
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA)
            == PackageManager.PERMISSION_GRANTED) startCamera()
        else permissionLauncher.launch(Manifest.permission.CAMERA)
    }

    private fun buildInterface() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0xFF080D18.toInt())
            setPadding(14, 8, 14, 12)
        }
        val heading = TextView(this).apply {
            text = "AI CAMERA PRO  ✦"
            textSize = 21f
            setTextColor(0xFFF3F6FF.toInt())
            gravity = Gravity.CENTER
            setPadding(8, 14, 8, 8)
        }
        status = TextView(this).apply {
            text = "正在准备相机…"
            textSize = 12f
            setTextColor(0xFF9FB0C8.toInt())
            gravity = Gravity.CENTER
            setPadding(8, 2, 8, 8)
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
        root.addView(heading)
        root.addView(status)
        val aiPill = TextView(this).apply {
            text = "✦  AI 自动模式 · 正在分析画面"
            textSize = 13f
            setTextColor(0xFF8FE8D1.toInt())
            gravity = Gravity.CENTER
            setPadding(12, 10, 12, 10)
            background = rounded(0xFF132B32.toInt(), 18)
        }
        root.addView(aiPill, LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, 8, 0, 10) })
        root.addView(previewFrame, LinearLayout.LayoutParams(-1, 0, 1f))

        val quick = LinearLayout(this).apply {
            gravity = Gravity.CENTER
            orientation = LinearLayout.HORIZONTAL
        }
        quick.addView(makeButton("切换镜头") {
            lensFacing = if (lensFacing == CameraSelector.LENS_FACING_BACK)
                CameraSelector.LENS_FACING_FRONT else CameraSelector.LENS_FACING_BACK
            startCamera()
        }, weighted())
        quick.addView(makeButton("闪光灯") {
            flashEnabled = !flashEnabled
            imageCapture?.flashMode = if (flashEnabled) ImageCapture.FLASH_MODE_ON else ImageCapture.FLASH_MODE_OFF
            Toast.makeText(this, if (flashEnabled) "闪光灯开启" else "闪光灯关闭", Toast.LENGTH_SHORT).show()
        }, weighted())
        quick.addView(makeButton("构图线") {
            gridVisible = !gridVisible
            previewFrame.getChildAt(1).visibility = if (gridVisible) View.VISIBLE else View.GONE
        }, weighted())
        quick.addView(makeButton("定时:关") {
            timerSeconds = when (timerSeconds) { 0 -> 3; 3 -> 10; else -> 0 }
            (it as Button).text = "定时:${if (timerSeconds == 0) "关" else "${timerSeconds}s"}"
        }, weighted())
        root.addView(quick)

        val proToggle = makeButton("专业参数  ⚙") {
            proPanel.visibility = if (proPanel.visibility == View.VISIBLE) View.GONE else View.VISIBLE
        }
        root.addView(proToggle, LinearLayout.LayoutParams(-1, 44).apply { setMargins(0, 8, 0, 4) })
        proPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(0xFF151E2D.toInt(), 18)
            setPadding(12, 8, 12, 8)
            visibility = View.GONE
        }

        val zoomRow = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        zoomValue = smallLabel("变焦 1.0x")
        zoomRow.addView(zoomValue)
        val zoomSeek = SeekBar(this).apply {
            max = 100
            progress = 0
            setOnSeekBarChangeListener(simpleSeek { value ->
                val ratio = currentZoomMin + (currentZoomMax - currentZoomMin) * value / 100f
                camera?.cameraControl?.setZoomRatio(ratio)
                zoomValue.text = "变焦 ${"%.1f".format(ratio)}x"
            })
        }
        zoomRow.addView(zoomSeek, LinearLayout.LayoutParams(0, 42, 1f))
        proPanel.addView(zoomRow)

        val exposureRow = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        exposureValue = smallLabel("曝光 0")
        exposureRow.addView(exposureValue)
        val exposureSeek = SeekBar(this).apply {
            max = 20
            progress = 10
            setOnSeekBarChangeListener(simpleSeek { value ->
                val index = (exposureMin + (exposureMax - exposureMin) * value / 20f).roundToInt()
                camera?.cameraControl?.setExposureCompensationIndex(index)
                exposureValue.text = "曝光 ${if (index > 0) "+" else ""}$index"
            })
        }
        exposureRow.addView(exposureSeek, LinearLayout.LayoutParams(0, 42, 1f))
        proPanel.addView(exposureRow)
        root.addView(proPanel)

        val bottom = LinearLayout(this).apply { gravity = Gravity.CENTER }
        bottom.addView(makeButton("●   拍  照") { takePhoto() }, LinearLayout.LayoutParams(-1, 62))
        root.addView(bottom)
        setContentView(root)
    }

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
                val preview = Preview.Builder().build().also {
                    it.setSurfaceProvider(previewView.surfaceProvider)
                }
                imageCapture = ImageCapture.Builder()
                    .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                    .setFlashMode(if (flashEnabled) ImageCapture.FLASH_MODE_ON else ImageCapture.FLASH_MODE_OFF)
                    .build()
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
                val range = camera!!.cameraInfo.exposureState.exposureCompensationRange
                exposureMin = range.lower
                exposureMax = range.upper
                flashEnabled = flashEnabled && camera!!.cameraInfo.hasFlashUnit()
                status.text = if (lensFacing == CameraSelector.LENS_FACING_BACK)
                    "后置镜头 · 点按对焦 · AI 场景识别准备就绪"
                else "前置镜头 · 点按对焦 · AI 场景识别运行中"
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
        val input = InputImage.fromMediaImage(mediaImage, proxy.imageInfo.rotationDegrees)
        labeler.process(input)
            .addOnSuccessListener { labels ->
                val best = labels.maxByOrNull { it.confidence }
                if (best != null && best.confidence >= 0.55f) {
                    runOnUiThread {
                        status.text = "识别场景：${best.text} · ${(best.confidence * 100).roundToInt()}%"
                    }
                }
            }
            .addOnFailureListener {
                // Keep the camera preview running if on-device recognition fails.
            }
            .addOnCompleteListener { proxy.close() }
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

    override fun onDestroy() {
        super.onDestroy()
        handler.removeCallbacksAndMessages(null)
        analysisExecutor.shutdown()
        labeler.close()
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
