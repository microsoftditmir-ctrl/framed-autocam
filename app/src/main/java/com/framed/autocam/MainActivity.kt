package com.framed.autocam

import android.Manifest
import android.animation.ValueAnimator
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PointF
import android.graphics.Rect
import android.graphics.RectF
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.view.KeyEvent
import android.view.TextureView
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.widget.Button
import android.widget.LinearLayout
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.AspectRatio
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ExperimentalGetImage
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
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetectorOptions
import com.google.mlkit.vision.objects.ObjectDetection
import com.google.mlkit.vision.objects.defaults.ObjectDetectorOptions
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sqrt

class MainActivity : AppCompatActivity(), SensorEventListener {

    private enum class Mode { IDLE, SCANNING, TRACKING }

    private lateinit var previewView: PreviewView
    private lateinit var overlayView: FramingOverlayView
    private lateinit var lensRow: LinearLayout
    private lateinit var btnAuto: Button
    private lateinit var btnFilm: Button
    private lateinit var btnAutoShot: Button
    private lateinit var btnFlash: Button
    private lateinit var btnGrid: Button
    private lateinit var btnShutter: View

    private var camera: Camera? = null
    private var imageCapture: ImageCapture? = null
    private lateinit var cameraExecutor: ExecutorService
    private var zoomAnimator: ValueAnimator? = null

    private var lensBuilt = false
    private var lensStops: List<Float> = emptyList()
    private val lensButtons = mutableListOf<Button>()

    private val flashModes = intArrayOf(
        ImageCapture.FLASH_MODE_OFF, ImageCapture.FLASH_MODE_AUTO, ImageCapture.FLASH_MODE_ON
    )
    private val flashLabels = arrayOf("FLASH: OFF", "FLASH: AUTO", "FLASH: ON")
    private var flashIndex = 0

    private var sensorManager: SensorManager? = null
    private var smoothedRoll = 0f

    @Volatile private var mode = Mode.IDLE
    @Volatile private var saving = false
    @Volatile private var autoShot = true
    @Volatile private var filmIndex = 0
    @Volatile private var autoLook: FilmLook.Look = FilmLook.byName("KODAK GOLD")
    private var idleFrames = 0
    private var boxW = 0.3f
    private var boxH = 0.3f

    // Only touched on the analysis thread
    private var scanFrames = 0
    private var trackFrames = 0
    private var lostFrames = 0
    private var lockedFrames = 0
    private var targetPoint: PointF? = null
    private var lastSubject: PointF? = null
    private val requiredLockFrames = 12
    private val settleFrames = 15

    private val objectDetector by lazy {
        val options = ObjectDetectorOptions.Builder()
            .setDetectorMode(ObjectDetectorOptions.STREAM_MODE)
            .enableMultipleObjects()
            .build()
        ObjectDetection.getClient(options)
    }

    private val faceDetector by lazy {
        val options = FaceDetectorOptions.Builder()
            .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_FAST)
            .setMinFaceSize(0.08f)
            .build()
        FaceDetection.getClient(options)
    }

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) startCamera()
        else Toast.makeText(this, "Camera permission required", Toast.LENGTH_LONG).show()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        previewView = findViewById(R.id.previewView)
        overlayView = findViewById(R.id.overlayView)
        lensRow = findViewById(R.id.lensRow)
        btnAuto = findViewById(R.id.btnAuto)
        btnFilm = findViewById(R.id.btnFilm)
        btnAutoShot = findViewById(R.id.btnAutoShot)
        btnFlash = findViewById(R.id.btnFlash)
        btnGrid = findViewById(R.id.btnGrid)
        btnShutter = findViewById(R.id.btnShutter)

        // COMPATIBLE mode uses a TextureView, which lets us tint the live preview with the film look
        previewView.implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        previewView.previewStreamState.observe(this) { s ->
            if (s == PreviewView.StreamState.STREAMING) applyLivePreview()
        }

        cameraExecutor = Executors.newSingleThreadExecutor()
        sensorManager = getSystemService(Context.SENSOR_SERVICE) as SensorManager

        btnAuto.setOnClickListener { if (mode == Mode.IDLE) startScan() else stopScan(true) }
        btnShutter.setOnClickListener { capturePhoto(mode != Mode.IDLE) }
        btnFilm.setOnClickListener {
            filmIndex = (filmIndex + 1) % FilmLook.ALL.size
            btnFilm.text = "FILM: ${FilmLook.ALL[filmIndex].name}"
            applyLivePreview()
            if (mode == Mode.IDLE) overlayView.update(null, null, 0f, 0f, false, 0f, filmHint())
        }
        btnAutoShot.setOnClickListener {
            autoShot = !autoShot
            btnAutoShot.text = if (autoShot) "AUTO-SHOT: ON" else "AUTO-SHOT: OFF"
        }
        btnFlash.setOnClickListener {
            flashIndex = (flashIndex + 1) % flashModes.size
            imageCapture?.flashMode = flashModes[flashIndex]
            btnFlash.text = flashLabels[flashIndex]
        }
        btnGrid.setOnClickListener {
            overlayView.showGrid = !overlayView.showGrid
            btnGrid.text = if (overlayView.showGrid) "GRID: ON" else "GRID: OFF"
        }

        btnFilm.text = "FILM: ${FilmLook.ALL[filmIndex].name}"
        overlayView.onTap = { x, y -> focusAt(x, y) }
        overlayView.onPinch = { factor ->
            val cam = camera
            val zs = cam?.cameraInfo?.zoomState?.value
            if (cam != null && zs != null) {
                if (mode != Mode.IDLE) stopScan(false)
                zoomAnimator?.cancel()
                val z = (zs.zoomRatio * factor).coerceIn(zs.minZoomRatio, zs.maxZoomRatio)
                cam.cameraControl.setZoomRatio(z)
            }
        }

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA)
            == PackageManager.PERMISSION_GRANTED
        ) startCamera() else permissionLauncher.launch(Manifest.permission.CAMERA)
    }

    override fun onResume() {
        super.onResume()
        val accel = sensorManager?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        if (accel != null) sensorManager?.registerListener(this, accel, SensorManager.SENSOR_DELAY_UI)
    }

    override fun onPause() {
        super.onPause()
        sensorManager?.unregisterListener(this)
    }

    override fun onSensorChanged(event: SensorEvent) {
        val ax = event.values[0]
        val ay = event.values[1]
        val angle = Math.toDegrees(atan2(ax.toDouble(), ay.toDouble())).toFloat()
        smoothedRoll = smoothedRoll * 0.8f + angle * 0.2f
        overlayView.setRoll(smoothedRoll)
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    /** Volume buttons work as a shutter. */
    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (keyCode == KeyEvent.KEYCODE_VOLUME_DOWN || keyCode == KeyEvent.KEYCODE_VOLUME_UP) {
            capturePhoto(mode != Mode.IDLE)
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    // ---------------------------------------------------------------- camera setup

    private fun startCamera() {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            val provider = future.get()

            val preview = Preview.Builder()
                .setTargetAspectRatio(AspectRatio.RATIO_4_3)
                .build()
                .also { it.setSurfaceProvider(previewView.surfaceProvider) }

            imageCapture = ImageCapture.Builder()
                .setTargetAspectRatio(AspectRatio.RATIO_4_3)
                .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
                .setFlashMode(flashModes[flashIndex])
                .build()

            val analysis = ImageAnalysis.Builder()
                .setTargetAspectRatio(AspectRatio.RATIO_4_3)
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .build()
                .also { it.setAnalyzer(cameraExecutor) { proxy -> processFrame(proxy) } }

            provider.unbindAll()
            val cam = provider.bindToLifecycle(
                this, CameraSelector.DEFAULT_BACK_CAMERA, preview, imageCapture, analysis
            )
            camera = cam

            cam.cameraInfo.zoomState.observe(this) { state ->
                if (state != null) {
                    if (!lensBuilt) {
                        lensBuilt = true
                        buildLensButtons(state.minZoomRatio, state.maxZoomRatio)
                    }
                    highlightLens(state.zoomRatio)
                }
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun buildLensButtons(minZ: Float, maxZ: Float) {
        lensRow.removeAllViews()
        lensButtons.clear()
        lensStops = listOf(minZ, 1f, 2f, 3f, 5f, 10f)
            .filter { it >= minZ - 0.01f && it <= maxZ + 0.01f }
            .distinctBy { (it * 10).roundToInt() }
        for (z in lensStops) {
            val label = if (z < 1f) String.format(Locale.US, "%.1fx", z) else "${z.roundToInt()}x"
            val b = Button(this)
            b.text = label
            b.textSize = 13f
            b.isAllCaps = false
            b.minWidth = 0
            b.minimumWidth = 0
            b.setPadding(0, 0, 0, 0)
            val lp = LinearLayout.LayoutParams(0, dp(42), 1f)
            lp.marginEnd = dp(4)
            b.layoutParams = lp
            b.setOnClickListener {
                if (mode != Mode.IDLE) stopScan(false)
                animateZoomTo(z)
            }
            styleLens(b, false)
            lensRow.addView(b)
            lensButtons.add(b)
        }
    }

    private fun styleLens(b: Button, selected: Boolean) {
        b.setTextColor(if (selected) Color.BLACK else Color.WHITE)
        b.backgroundTintList = ColorStateList.valueOf(
            Color.parseColor(if (selected) "#F5C542" else "#2A2A2A")
        )
    }

    private fun highlightLens(zoom: Float) {
        if (lensStops.isEmpty()) return
        var best = 0
        for (i in lensStops.indices) {
            if (abs(lensStops[i] - zoom) < abs(lensStops[best] - zoom)) best = i
        }
        val close = abs(lensStops[best] - zoom) < 0.25f
        for (i in lensButtons.indices) styleLens(lensButtons[i], close && i == best)
    }

    private fun applyLivePreview() {
        var tv: View? = null
        for (i in 0 until previewView.childCount) {
            val c = previewView.getChildAt(i)
            if (c is TextureView) { tv = c; break }
        }
        if (tv == null) return
        val look = effectiveLook()
        if (look.name == "NATURAL") {
            tv.setLayerType(View.LAYER_TYPE_NONE, null)
        } else {
            val p = Paint()
            p.colorFilter = ColorMatrixColorFilter(FilmLook.colorMatrix(look))
            tv.setLayerType(View.LAYER_TYPE_HARDWARE, p)
        }
    }

    private fun effectiveLook(): FilmLook.Look {
        val l = FilmLook.ALL[filmIndex]
        return if (l.name == "AUTO") autoLook else l
    }

    private fun filmHint(): String =
        if (FilmLook.ALL[filmIndex].name == "AUTO") "Auto film: picks a look for each scene"
        else "Film: ${FilmLook.ALL[filmIndex].name}"

    private fun dp(v: Int) = (v * resources.displayMetrics.density).roundToInt()

    // ---------------------------------------------------------------- auto frame

    private fun startScan() {
        scanFrames = 0; trackFrames = 0; lostFrames = 0; lockedFrames = 0
        targetPoint = null; lastSubject = null
        overlayView.update(null, null, 0f, 0f, false, 0f, "Scanning for the best shot...")
        overlayView.setScanning(true)
        animateZoomTo(1f)
        mode = Mode.SCANNING
        btnAuto.text = "STOP"
    }

    private fun stopScan(resetZoom: Boolean) {
        mode = Mode.IDLE
        btnAuto.text = "AUTO FRAME"
        overlayView.update(null, null, 0f, 0f, false, 0f, "Tap AUTO FRAME to find the best shot")
        overlayView.setScanning(false)
        if (resetZoom) animateZoomTo(1f)
    }

    @androidx.annotation.OptIn(ExperimentalGetImage::class)
    private fun processFrame(proxy: ImageProxy) {
        if (saving) { proxy.close(); return }
        if (mode == Mode.IDLE) {
            // while idle, keep the AUTO film look matched to the scene
            if (FilmLook.ALL[filmIndex].name == "AUTO") {
                idleFrames++
                if (idleFrames % 20 == 0) {
                    try {
                        val look = FilmLook.pickAuto(smallRotatedBitmap(proxy, proxy.imageInfo.rotationDegrees))
                        if (look.name != autoLook.name) {
                            autoLook = look
                            runOnUiThread { applyLivePreview() }
                        }
                    } catch (e: Exception) {
                        // ignore
                    }
                }
            }
            proxy.close()
            return
        }
        val media = proxy.image
        if (media == null) { proxy.close(); return }

        val closed = AtomicBoolean(false)
        fun closeOnce() { if (closed.compareAndSet(false, true)) proxy.close() }

        val rotation = proxy.imageInfo.rotationDegrees
        val swap = rotation == 90 || rotation == 270
        val viewW = (if (swap) proxy.height else proxy.width).toFloat()
        val viewH = (if (swap) proxy.width else proxy.height).toFloat()
        fun norm(b: Rect) = RectF(b.left / viewW, b.top / viewH, b.right / viewW, b.bottom / viewH)

        try {
            val input = InputImage.fromMediaImage(media, rotation)
            faceDetector.process(input)
                .addOnSuccessListener(cameraExecutor) { faces ->
                    val faceBoxes = faces.map { norm(it.boundingBox) }
                    objectDetector.process(input)
                        .addOnSuccessListener(cameraExecutor) { objs ->
                            try {
                                handleDetections(faceBoxes, objs.map { norm(it.boundingBox) }, proxy, rotation)
                            } catch (e: Exception) {
                                // ignore a bad frame
                            }
                        }
                        .addOnCompleteListener(cameraExecutor) { closeOnce() }
                }
                .addOnFailureListener(cameraExecutor) { closeOnce() }
        } catch (e: Exception) {
            closeOnce()
        }
    }

    private fun handleDetections(faces: List<RectF>, objs: List<RectF>, proxy: ImageProxy, rotation: Int) {
        when (mode) {
            Mode.SCANNING -> {
                scanFrames++
                if (scanFrames < 6) return // let the wide view settle first

                val face = faces.maxByOrNull { it.width() * it.height() }
                var anchor: RectF? = face ?: objs.maxByOrNull { it.width() * it.height() }
                if (anchor == null && scanFrames >= 14) {
                    anchor = CompositionAnalyzer.findSaliencyHotspot(smallRotatedBitmap(proxy, rotation))
                }
                if (anchor == null) return

                val maxZ = camera?.cameraInfo?.zoomState?.value?.maxZoomRatio ?: 1f
                val plan = CompositionAnalyzer.plan(anchor, maxZ, face != null)
                targetPoint = plan.target
                lastSubject = plan.subjectAfterZoom
                boxW = (anchor.width() * plan.zoom).coerceIn(0.1f, 0.9f)
                boxH = (anchor.height() * plan.zoom).coerceIn(0.1f, 0.9f)
                trackFrames = 0; lostFrames = 0; lockedFrames = 0
                mode = Mode.TRACKING
                val bw = boxW
                val bh = boxH
                runOnUiThread {
                    overlayView.setScanning(false)
                    overlayView.update(plan.subjectAfterZoom, plan.target, bw, bh, false, 0f, "Zooming in...")
                    animateZoomTo(plan.zoom)
                }
            }

            Mode.TRACKING -> {
                trackFrames++
                val target = targetPoint ?: return
                val prev = lastSubject ?: PointF(0.5f, 0.5f)

                // follow the detection closest to where the subject was
                val all = faces + objs
                val nearest = all.minByOrNull { hypot(it.centerX() - prev.x, it.centerY() - prev.y) }
                var subject: PointF? = nearest?.let { PointF(it.centerX(), it.centerY()) }
                    ?.takeIf { hypot(it.x - prev.x, it.y - prev.y) < 0.45f }

                if (subject != null && nearest != null) {
                    boxW = nearest.width().coerceIn(0.1f, 0.9f)
                    boxH = nearest.height().coerceIn(0.1f, 0.9f)
                } else if (all.isEmpty()) {
                    // nothing recognized (scenery, buildings): follow the busiest area instead
                    val hot = CompositionAnalyzer.findSaliencyHotspot(smallRotatedBitmap(proxy, rotation))
                    val c = PointF(hot.centerX(), hot.centerY())
                    if (hypot(c.x - prev.x, c.y - prev.y) < 0.45f) {
                        subject = PointF(prev.x * 0.6f + c.x * 0.4f, prev.y * 0.6f + c.y * 0.4f)
                        boxW = 0.3f
                        boxH = 0.3f
                    }
                }
                val bw = boxW
                val bh = boxH

                if (subject == null) {
                    lostFrames++
                    lockedFrames = 0
                    if (lostFrames > 25) {
                        scanFrames = 0
                        mode = Mode.SCANNING
                        runOnUiThread {
                            overlayView.update(null, null, 0f, 0f, false, 0f, "Lost the subject, rescanning...")
                            overlayView.setScanning(true)
                            animateZoomTo(1f)
                        }
                    } else {
                        runOnUiThread {
                            overlayView.update(null, target, bw, bh, false, 0f, "Keep the subject in view")
                        }
                    }
                    return
                }

                lostFrames = 0
                lastSubject = subject
                val dx = target.x - subject.x
                val dy = target.y - subject.y
                val aligned = hypot(dx, dy) < 0.07f

                if (trackFrames >= settleFrames && aligned) lockedFrames++
                else lockedFrames = max(0, lockedFrames - 2)
                val progress = (lockedFrames.toFloat() / requiredLockFrames).coerceIn(0f, 1f)

                val hint = when {
                    trackFrames < settleFrames -> "Zooming in..."
                    aligned && autoShot -> "Hold steady..."
                    aligned -> "Perfect - tap the shutter"
                    abs(dx) >= abs(dy) -> if (dx > 0) "Move camera LEFT  \u2190" else "Move camera RIGHT  \u2192"
                    else -> if (dy > 0) "Tilt camera UP  \u2191" else "Tilt camera DOWN  \u2193"
                }

                val fire = autoShot && lockedFrames >= requiredLockFrames
                if (fire) mode = Mode.IDLE
                val subj = subject

                runOnUiThread {
                    overlayView.update(subj, target, bw, bh, aligned, progress, hint)
                    if (fire) {
                        btnAuto.text = "AUTO FRAME"
                        capturePhoto(true)
                    }
                }
            }

            Mode.IDLE -> Unit
        }
    }

    private fun smallRotatedBitmap(proxy: ImageProxy, rotation: Int): Bitmap {
        val bmp = proxy.toBitmap()
        val rotW = if (rotation % 180 == 0) bmp.width else bmp.height
        val s = 160f / rotW
        val m = Matrix()
        m.postRotate(rotation.toFloat())
        m.postScale(s, s)
        return Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
    }

    // ---------------------------------------------------------------- zoom + focus

    private fun animateZoomTo(target: Float) {
        val cam = camera ?: return
        val zs = cam.cameraInfo.zoomState.value
        val minZ = zs?.minZoomRatio ?: 1f
        val maxZ = zs?.maxZoomRatio ?: 1f
        val to = target.coerceIn(minZ, max(minZ, maxZ))
        val from = zs?.zoomRatio ?: 1f
        zoomAnimator?.cancel()
        if (abs(from - to) < 0.02f) return
        zoomAnimator = ValueAnimator.ofFloat(from, to).apply {
            duration = 600L
            interpolator = DecelerateInterpolator()
            addUpdateListener { cam.cameraControl.setZoomRatio(it.animatedValue as Float) }
            start()
        }
    }

    private fun focusAt(x: Float, y: Float) {
        val cam = camera ?: return
        val point = previewView.meteringPointFactory.createPoint(x, y)
        val action = FocusMeteringAction.Builder(
            point, FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE
        ).setAutoCancelDuration(3, TimeUnit.SECONDS).build()
        cam.cameraControl.startFocusAndMetering(action)
        overlayView.showFocus(x, y)
    }

    // ---------------------------------------------------------------- capture + save

    private fun capturePhoto(resetZoomAfter: Boolean) {
        val capture = imageCapture ?: return
        if (saving) return
        saving = true
        val selected = FilmLook.ALL[filmIndex]

        capture.takePicture(cameraExecutor, object : ImageCapture.OnImageCapturedCallback() {
            override fun onCaptureSuccess(image: ImageProxy) {
                var ok = false
                var usedName = selected.name
                try {
                    val rotation = image.imageInfo.rotationDegrees
                    var bmp = image.toBitmap()
                    if (rotation != 0) {
                        val m = Matrix()
                        m.postRotate(rotation.toFloat())
                        bmp = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
                    }
                    // keep memory use sane on very high resolution captures
                    val pixels = bmp.width.toLong() * bmp.height.toLong()
                    if (pixels > 24_000_000L) {
                        val s = sqrt(24_000_000.0 / pixels.toDouble()).toFloat()
                        bmp = Bitmap.createScaledBitmap(
                            bmp, (bmp.width * s).toInt(), (bmp.height * s).toInt(), true
                        )
                    }
                    val look = if (selected.name == "AUTO") FilmLook.pickAuto(bmp) else selected
                    usedName = look.name
                    ok = saveBitmap(FilmLook.apply(bmp, look))
                } catch (e: Throwable) {
                    ok = false
                } finally {
                    image.close()
                    mode = Mode.IDLE
                    saving = false
                }
                runOnUiThread {
                    btnAuto.text = "AUTO FRAME"
                    Toast.makeText(
                        this@MainActivity,
                        if (ok) "Saved ($usedName) to Pictures/FramedAutoCam" else "Could not save photo",
                        Toast.LENGTH_SHORT
                    ).show()
                    overlayView.update(null, null, 0f, 0f, false, 0f, "Saved! Tap AUTO FRAME for the next one")
                    overlayView.setScanning(false)
                    if (resetZoomAfter) animateZoomTo(1f)
                }
            }

            override fun onError(exception: ImageCaptureException) {
                saving = false
                runOnUiThread {
                    Toast.makeText(this@MainActivity, "Capture failed: ${exception.message}", Toast.LENGTH_SHORT).show()
                }
            }
        })
    }

    private fun saveBitmap(bitmap: Bitmap): Boolean {
        val name = "FRAMED_${SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())}.jpg"
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, name)
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/FramedAutoCam")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
        }
        val uri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return false
        val written = contentResolver.openOutputStream(uri)?.use {
            bitmap.compress(Bitmap.CompressFormat.JPEG, 95, it)
        } ?: false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val done = ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }
            contentResolver.update(uri, done, null, null)
        }
        return written
    }

    override fun onDestroy() {
        super.onDestroy()
        zoomAnimator?.cancel()
        cameraExecutor.shutdown()
        objectDetector.close()
        faceDetector.close()
    }
}
