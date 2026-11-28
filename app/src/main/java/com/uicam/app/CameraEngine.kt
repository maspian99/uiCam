@file:OptIn(ExperimentalCamera2Interop::class)

package com.uicam.app

import android.Manifest
import android.annotation.SuppressLint
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.AspectRatio
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.extensions.ExtensionMode
import androidx.camera.extensions.ExtensionsManager
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.FallbackStrategy
import androidx.camera.video.MediaStoreOutputOptions
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.Recording
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
import androidx.camera.view.PreviewView
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.coroutines.resume
import kotlin.math.roundToInt

enum class Mode { CINEMATIC, VIDEO, PHOTO }
enum class FlashMode { OFF, AUTO, ON }

class CameraEngine(private val ctx: Context) {

    val previewView = PreviewView(ctx).apply {
        implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        scaleType = PreviewView.ScaleType.FILL_CENTER
    }
    private val main = ContextCompat.getMainExecutor(ctx)

    private var provider: ProcessCameraProvider? = null
    private var extMgr: ExtensionsManager? = null
    private var owner: LifecycleOwner? = null
    private var camera: Camera? = null
    private var imageCapture: ImageCapture? = null
    private var videoCapture: VideoCapture<Recorder>? = null
    private var recording: Recording? = null

    // ---------- state UI ----------
    var facing by mutableIntStateOf(CameraSelector.LENS_FACING_BACK)
    var mode by mutableStateOf(Mode.PHOTO)
    var flash by mutableStateOf(FlashMode.OFF)
    var live by mutableStateOf(false)
    var stabOn by mutableStateOf(false)
    var grid by mutableStateOf(false)
    var timer by mutableIntStateOf(0)            // 0 / 3 / 10 detik
    var ratio43 by mutableStateOf(true)
    var mirrorFront by mutableStateOf(true)
    var videoQuality by mutableIntStateOf(1)     // 0=HD 1=FHD 2=4K
    var zoom by mutableFloatStateOf(1f)
    var minZ by mutableFloatStateOf(1f)
    var maxZ by mutableFloatStateOf(1f)
    var countdown by mutableIntStateOf(0)
    var screenFlash by mutableStateOf(false)
    var recordingNow by mutableStateOf(false)
    var lastUri by mutableStateOf<Uri?>(null)
    var message by mutableStateOf<String?>(null)

    // ---------- kemampuan HP ----------
    var hasOis by mutableStateOf(false)
    var hasEis by mutableStateOf(false)
    var hasFlash by mutableStateOf(false)
    var teleRatio by mutableStateOf<Float?>(null)
    var bokehAvailable by mutableStateOf(false)

    val hardwareStab get() = hasOis || hasEis
    val stabLabel get() = if (hardwareStab) "Stabilizer+" else "Stabilizer"
    val softwareStabActive get() = stabOn && !hardwareStab

    fun start(o: LifecycleOwner) {
        owner = o
        val f = ProcessCameraProvider.getInstance(ctx)
        f.addListener({
            provider = f.get()
            try {
                val ef = ExtensionsManager.getInstanceAsync(ctx, provider!!)
                ef.addListener({
                    extMgr = try { ef.get() } catch (e: Exception) { null }
                    bind()
                }, main)
            } catch (e: Throwable) {
                bind()
            }
        }, main)
    }

    // ---------- deteksi OIS / EIS / flash / tele ----------
    private fun detect() {
        val cm = ctx.getSystemService(Context.CAMERA_SERVICE) as CameraManager
        val want = if (facing == CameraSelector.LENS_FACING_BACK)
            CameraCharacteristics.LENS_FACING_BACK else CameraCharacteristics.LENS_FACING_FRONT
        val id = cm.cameraIdList.firstOrNull {
            cm.getCameraCharacteristics(it).get(CameraCharacteristics.LENS_FACING) == want
        } ?: return
        val ch = cm.getCameraCharacteristics(id)
        hasOis = ch.get(CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION)
            ?.contains(1) == true
        hasEis = ch.get(CameraCharacteristics.CONTROL_AVAILABLE_VIDEO_STABILIZATION_MODES)
            ?.contains(1) == true
        hasFlash = ch.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true

        teleRatio = null
        if (want == CameraCharacteristics.LENS_FACING_BACK && Build.VERSION.SDK_INT >= 28) {
            try {
                val eq = ch.physicalCameraIds.mapNotNull { pid ->
                    val c = cm.getCameraCharacteristics(pid)
                    val fl = c.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.firstOrNull()
                    val w = c.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)?.width
                    if (fl != null && w != null && w > 0f) fl * 36f / w else null
                }
                if (eq.size >= 2) {
                    val mainEq = eq.filter { it in 20f..35f }.minOrNull() ?: eq.sorted()[eq.size / 2]
                    val t = eq.max() / mainEq
                    if (t >= 1.8f) teleRatio = (t * 2).roundToInt() / 2f
                }
            } catch (_: Exception) {}
        }
    }

    // ---------- bind kamera ----------
    fun bind() {
        val p = provider ?: return
        val o = owner ?: return
        detect()
        p.unbindAll()

        val base = CameraSelector.Builder().requireLensFacing(facing).build()
        val ar = if (ratio43) AspectRatio.RATIO_4_3 else AspectRatio.RATIO_16_9

        val pb = Preview.Builder().setTargetAspectRatio(ar)
        if (stabOn && hardwareStab) {
            // Stabilizer+ : OIS + EIS lewat Camera2 interop
            Camera2Interop.Extender(pb)
                .setCaptureRequestOption(
                    CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE,
                    CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_ON
                )
                .setCaptureRequestOption(
                    CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE,
                    CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_ON
                )
        }
        val preview = pb.build().also { it.setSurfaceProvider(previewView.surfaceProvider) }
        val ic = ImageCapture.Builder()
            .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
            .setTargetAspectRatio(ar).build()
        imageCapture = ic
        videoCapture = null

        val bokehSel = try {
            extMgr?.takeIf { it.isExtensionAvailable(base, ExtensionMode.BOKEH) }
                ?.getExtensionEnabledCameraSelector(base, ExtensionMode.BOKEH)
        } catch (e: Exception) { null }
        bokehAvailable = bokehSel != null

        try {
            if (mode == Mode.CINEMATIC && bokehSel != null) {
                camera = p.bindToLifecycle(o, bokehSel, preview, ic)
            } else {
                if (mode == Mode.CINEMATIC) message = "Bokeh tidak didukung di HP ini"
                val q = when (videoQuality) {
                    0 -> Quality.HD; 2 -> Quality.UHD; else -> Quality.FHD
                }
                val rec = Recorder.Builder()
                    .setQualitySelector(QualitySelector.from(q, FallbackStrategy.lowerQualityOrHigherThan(Quality.SD)))
                    .build()
                val vc = VideoCapture.withOutput(rec)
                camera = try {
                    p.bindToLifecycle(o, base, preview, ic, vc).also { videoCapture = vc }
                } catch (e: Exception) {
                    p.unbindAll()
                    videoCapture = null
                    p.bindToLifecycle(o, base, preview, ic)
                }
            }
            camera?.cameraInfo?.zoomState?.observe(o) { zs ->
                minZ = zs.minZoomRatio; maxZ = zs.maxZoomRatio; zoom = zs.zoomRatio
            }
        } catch (e: Exception) {
            message = "Gagal membuka kamera: ${e.message}"
        }
    }

    fun flip() {
        facing = if (facing == CameraSelector.LENS_FACING_BACK)
            CameraSelector.LENS_FACING_FRONT else CameraSelector.LENS_FACING_BACK
        bind()
    }

    fun selectMode(m: Mode) {
        if (recordingNow || m == mode) return
        val rebind = (m == Mode.CINEMATIC) || (mode == Mode.CINEMATIC)
        mode = m
        if (rebind) bind()
    }

    // ---------- zoom & fokus ----------
    suspend fun smoothZoomTo(t: Float) {
        val target = t.coerceIn(minZ, maxZ)
        Animatable(zoom).animateTo(target, tween(500, easing = FastOutSlowInEasing)) {
            try { camera?.cameraControl?.setZoomRatio(value) } catch (_: Exception) {}
        }
    }

    fun pinch(factor: Float) {
        camera?.cameraControl?.setZoomRatio((zoom * factor).coerceIn(minZ, maxZ))
    }

    fun focus(x: Float, y: Float) {
        val pt = previewView.meteringPointFactory.createPoint(x, y)
        camera?.cameraControl?.startFocusAndMetering(FocusMeteringAction.Builder(pt).build())
    }

    // ---------- shutter ----------
    suspend fun shutter() {
        if (recordingNow) { stopVideo(); return }
        if (mode == Mode.VIDEO && videoCapture != null) { startVideo(); return }
        if (timer > 0) {
            for (i in timer downTo 1) { countdown = i; delay(1000) }
            countdown = 0
        }
        photo()
    }

    private fun stamp() = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())

    private suspend fun blinkFlash() {
        if (facing == CameraSelector.LENS_FACING_BACK && hasFlash) {
            repeat(3) {
                camera?.cameraControl?.enableTorch(true); delay(90)
                camera?.cameraControl?.enableTorch(false); delay(70)
            }
        } else {
            repeat(2) { screenFlash = true; delay(90); screenFlash = false; delay(70) }
        }
    }

    private suspend fun photo() {
        val ic = imageCapture ?: return
        val back = facing == CameraSelector.LENS_FACING_BACK
        if (flash == FlashMode.ON) blinkFlash()
        ic.flashMode = when {
            !back || !hasFlash -> ImageCapture.FLASH_MODE_OFF
            flash == FlashMode.ON -> ImageCapture.FLASH_MODE_ON
            flash == FlashMode.AUTO -> ImageCapture.FLASH_MODE_AUTO
            else -> ImageCapture.FLASH_MODE_OFF
        }
        if (!back && flash == FlashMode.ON) screenFlash = true

        val name = (if (live) "LIVE_" else "IMG_") + stamp()
        var liveRec: Recording? = null
        if (live && videoCapture != null) {
            liveRec = startRec(name, audio = false)
            delay(700)   // beta v0.1: belum ada pre-roll
        }
        val uri = takeJpeg(name)
        screenFlash = false
        if (liveRec != null) { delay(1100); liveRec.stop() }
        if (uri != null) lastUri = uri else message = "Gagal menyimpan foto"
    }

    private suspend fun takeJpeg(name: String): Uri? = suspendCancellableCoroutine { c ->
        val ic = imageCapture
        if (ic == null) { c.resume(null); return@suspendCancellableCoroutine }
        val cv = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, name)
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            if (Build.VERSION.SDK_INT >= 29) put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/uiCam")
        }
        val meta = ImageCapture.Metadata().apply {
            isReversedHorizontal = facing == CameraSelector.LENS_FACING_FRONT && mirrorFront
        }
        val opts = ImageCapture.OutputFileOptions.Builder(
            ctx.contentResolver, MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cv
        ).setMetadata(meta).build()
        ic.takePicture(opts, main, object : ImageCapture.OnImageSavedCallback {
            override fun onImageSaved(r: ImageCapture.OutputFileResults) { c.resume(r.savedUri) }
            override fun onError(e: ImageCaptureException) { c.resume(null) }
        })
    }

    // ---------- video ----------
    @SuppressLint("MissingPermission")
    private fun startRec(name: String, audio: Boolean): Recording? {
        val vc = videoCapture ?: return null
        val cv = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, name)
            if (Build.VERSION.SDK_INT >= 29) put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/uiCam")
        }
        val out = MediaStoreOutputOptions.Builder(ctx.contentResolver, MediaStore.Video.Media.EXTERNAL_CONTENT_URI)
            .setContentValues(cv).build()
        var pr = vc.output.prepareRecording(ctx, out)
        val micOk = ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        if (audio && micOk) pr = pr.withAudioEnabled()
        return pr.start(main) { ev ->
            if (ev is VideoRecordEvent.Finalize && !ev.hasError()) lastUri = ev.outputResults.outputUri
        }
    }

    private fun startVideo() {
        recording = startRec("VID_" + stamp(), audio = true)
        recordingNow = recording != null
    }

    private fun stopVideo() {
        recording?.stop(); recording = null; recordingNow = false
    }
}
