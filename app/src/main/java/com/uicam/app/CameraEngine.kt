@file:OptIn(ExperimentalCamera2Interop::class)

package com.uicam.app

import android.Manifest
import android.annotation.SuppressLint
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.util.Range
import android.util.Rational
import android.view.Surface
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.AspectRatio
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.core.UseCase
import androidx.camera.core.UseCaseGroup
import androidx.camera.core.ViewPort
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
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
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
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.roundToInt

enum class Mode { CINEMATIC, VIDEO, PHOTO }
enum class FlashMode { OFF, AUTO, ON }

enum class Ratio(val label: String, val w: Int, val h: Int) {
    FULL("Penuh", 0, 0), R9_16("9:16", 9, 16), R3_4("4:3", 3, 4), R1_1("1:1", 1, 1), R2_3("3:2", 2, 3)
}

enum class StabMode(val label: String) {
    AUTO("Otomatis"), EIS("EIS video"), PREVIEW("EIS preview"), OIS("OIS saja"), SOFTWARE("Software gyro")
}

data class CustomLens(val label: String, val id: String, val front: Boolean)
data class CamRow(val id: String, val back: Boolean, val mm: Int?, val physical: String)

class CameraEngine(private val ctx: Context) {

    val previewView = PreviewView(ctx).apply {
        implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        scaleType = PreviewView.ScaleType.FILL_CENTER
    }
    private val main = ContextCompat.getMainExecutor(ctx)
    private val handler = Handler(Looper.getMainLooper())
    private val prefs = ctx.getSharedPreferences("uicam", Context.MODE_PRIVATE)

    private var provider: ProcessCameraProvider? = null
    private var extMgr: ExtensionsManager? = null
    private var owner: LifecycleOwner? = null
    private var camera: Camera? = null
    private var imageCapture: ImageCapture? = null
    private var videoCapture: VideoCapture<Recorder>? = null
    private var recording: Recording? = null

    // ---------- state UI ----------
    var facing by mutableIntStateOf(CameraSelector.LENS_FACING_BACK)
    var activeCamId by mutableStateOf<String?>(null)     // Camera ID manual (lensa tambahan)
    var mode by mutableStateOf(Mode.PHOTO)
    var flash by mutableStateOf(FlashMode.OFF)
    var live by mutableStateOf(false)
    var stabOn by mutableStateOf(false)
    var stabMode by mutableStateOf(StabMode.AUTO)
    var grid by mutableStateOf(false)
    var timer by mutableIntStateOf(0)
    var ratio by mutableStateOf(Ratio.R3_4)
    var mirrorFront by mutableStateOf(true)
    var videoQuality by mutableIntStateOf(1)
    var flashSpeed by mutableIntStateOf(1)               // 0 pelan, 1 sedang, 2 cepat
    var levelOn by mutableStateOf(true)
    var videoFps by mutableIntStateOf(30)
    var zoom by mutableFloatStateOf(1f)
    var minZ by mutableFloatStateOf(1f)
    var maxZ by mutableFloatStateOf(1f)
    var exposureIndex by mutableIntStateOf(0)
    var expMin by mutableIntStateOf(0)
    var expMax by mutableIntStateOf(0)
    var expStep by mutableFloatStateOf(0f)
    var defMinZ by mutableFloatStateOf(1f)               // rentang zoom kamera utama
    var defMaxZ by mutableFloatStateOf(1f)
    var countdown by mutableIntStateOf(0)
    var screenFlash by mutableStateOf(false)
    var recordingNow by mutableStateOf(false)
    var lastUri by mutableStateOf<Uri?>(null)
    var message by mutableStateOf<String?>(null)
    val customLenses = mutableStateListOf<CustomLens>()

    // ---------- kemampuan HP ----------
    var hasOis by mutableStateOf(false)
    var hasEis by mutableStateOf(false)
    var hasFlash by mutableStateOf(false)
    var stabModes by mutableStateOf<List<Int>>(emptyList())
    var stabDiag by mutableStateOf("-")
    var stabActive by mutableStateOf(false)
    var bindCount by mutableIntStateOf(0)
    var ultraId by mutableStateOf<String?>(null)
    var ultraRatio by mutableFloatStateOf(1f)
    var teleRatio by mutableStateOf<Float?>(null)
    var bokehAvailable by mutableStateOf(false)

    val hardwareStab get() = hasOis || hasEis
    val stabLabel get() = if (hardwareStab) "Stabilizer+" else "Stabilizer"
    val softwareStabActive
        get() = stabOn && (stabMode == StabMode.SOFTWARE || (stabMode == StabMode.AUTO && !hardwareStab))

    init { load() }

    // ---------- simpan / muat setelan ----------
    private fun load() {
        ratio = Ratio.values().getOrElse(prefs.getInt("ratio", 2)) { Ratio.R3_4 }
        stabMode = StabMode.values().getOrElse(prefs.getInt("stabMode", 0)) { StabMode.AUTO }
        stabOn = prefs.getBoolean("stabOn", false)
        grid = prefs.getBoolean("grid", true)
        mirrorFront = prefs.getBoolean("mirror", true)
        timer = prefs.getInt("timer", 0)
        videoQuality = prefs.getInt("vq", 1)
        flashSpeed = prefs.getInt("flashSpeed", 1)
        live = prefs.getBoolean("live", false)
        levelOn = prefs.getBoolean("level", true)
        videoFps = prefs.getInt("fps", 30)
        prefs.getString("lenses", "")?.split(";")?.filter { it.isNotBlank() }?.forEach {
            val p = it.split("|")
            if (p.size == 3) customLenses.add(CustomLens(p[0], p[1], p[2] == "F"))
        }
    }

    fun save() {
        prefs.edit()
            .putInt("ratio", ratio.ordinal).putInt("stabMode", stabMode.ordinal)
            .putBoolean("stabOn", stabOn).putBoolean("grid", grid).putBoolean("mirror", mirrorFront)
            .putInt("timer", timer).putInt("vq", videoQuality).putInt("flashSpeed", flashSpeed)
            .putBoolean("live", live).putBoolean("level", levelOn).putInt("fps", videoFps)
            .putString("lenses", customLenses.joinToString(";") {
                "${it.label}|${it.id}|${if (it.front) "F" else "B"}"
            })
            .apply()
    }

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

    // ---------- info kamera ----------
    private fun eqMm(c: CameraCharacteristics): Int? {
        val fl = c.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.firstOrNull()
        val w = c.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)?.width
        return if (fl != null && w != null && w > 0f) (fl * 36f / w).roundToInt() else null
    }

    fun cameraRows(): List<CamRow> {
        val cm = ctx.getSystemService(Context.CAMERA_SERVICE) as CameraManager
        return cm.cameraIdList.mapNotNull { id ->
            try {
                val c = cm.getCameraCharacteristics(id)
                val f = c.get(CameraCharacteristics.LENS_FACING)
                if (f == CameraCharacteristics.LENS_FACING_EXTERNAL) null
                else CamRow(
                    id, f == CameraCharacteristics.LENS_FACING_BACK, eqMm(c),
                    if (Build.VERSION.SDK_INT >= 28) c.physicalCameraIds.joinToString(",") else ""
                )
            } catch (e: Exception) { null }
        }
    }

    private fun detect() {
        val cm = ctx.getSystemService(Context.CAMERA_SERVICE) as CameraManager
        val want = if (facing == CameraSelector.LENS_FACING_BACK)
            CameraCharacteristics.LENS_FACING_BACK else CameraCharacteristics.LENS_FACING_FRONT
        val defId = cm.cameraIdList.firstOrNull {
            cm.getCameraCharacteristics(it).get(CameraCharacteristics.LENS_FACING) == want
        } ?: return
        val id = activeCamId ?: defId
        val ch = cm.getCameraCharacteristics(id)
        stabModes = ch.get(CameraCharacteristics.CONTROL_AVAILABLE_VIDEO_STABILIZATION_MODES)?.toList() ?: emptyList()
        hasEis = 1 in stabModes
        hasOis = ch.get(CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION)?.contains(1) == true
        hasFlash = cm.getCameraCharacteristics(defId).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true

        ultraId = null
        ultraRatio = 1f
        if (want == CameraCharacteristics.LENS_FACING_BACK) {
            try {
                val mainEq = eqMm(cm.getCameraCharacteristics(defId))?.toFloat()
                if (mainEq != null) {
                    var bestEq = Float.MAX_VALUE
                    for (cid in cm.cameraIdList) {
                        if (cid == defId) continue
                        val c = cm.getCameraCharacteristics(cid)
                        if (c.get(CameraCharacteristics.LENS_FACING) != want) continue
                        val eq = eqMm(c)?.toFloat() ?: continue
                        if (eq < mainEq * 0.75f && eq < bestEq) { bestEq = eq; ultraId = cid }
                    }
                    if (ultraId != null) ultraRatio = bestEq / mainEq
                }
            } catch (_: Exception) {}
        }

        teleRatio = null
        if (want == CameraCharacteristics.LENS_FACING_BACK && Build.VERSION.SDK_INT >= 28) {
            try {
                val dch = cm.getCameraCharacteristics(defId)
                val eq = dch.physicalCameraIds.mapNotNull { pid -> eqMm(cm.getCameraCharacteristics(pid))?.toFloat() }
                if (eq.size >= 2) {
                    val mainEq = eq.filter { it in 20f..35f }.minOrNull() ?: eq.sorted()[eq.size / 2]
                    val t = eq.max() / mainEq
                    if (t >= 1.8f) teleRatio = (t * 2).roundToInt() / 2f
                }
            } catch (_: Exception) {}
        }
    }

    // ---------- stabilizer ----------
    private val diagCb = object : CameraCaptureSession.CaptureCallback() {
        private var n = 0
        override fun onCaptureCompleted(s: CameraCaptureSession, r: CaptureRequest, res: TotalCaptureResult) {
            if (++n % 20 != 0) return
            val eis = res.get(CaptureResult.CONTROL_VIDEO_STABILIZATION_MODE)
            val ois = res.get(CaptureResult.LENS_OPTICAL_STABILIZATION_MODE)
            val t = "EIS=${eis ?: "-"} OIS=${ois ?: "-"}"
            val act = (eis ?: 0) in 1..2 || ois == 1
            handler.post {
                if (t != stabDiag) stabDiag = t
                if (act != stabActive) stabActive = act
            }
        }
    }

    private fun applyStab(pb: Preview.Builder, previewStab: Boolean) {
        val ext = Camera2Interop.Extender(pb)
        ext.setSessionCaptureCallback(diagCb)
        if (!stabOn) return
        var eis: Int? = null
        var ois = false
        if (previewStab) {
            ois = hasOis   // EIS preview diatur CameraX lewat setPreviewStabilizationEnabled
        } else when (stabMode) {
            StabMode.AUTO -> { if (hasEis) eis = 1; ois = hasOis }
            StabMode.EIS, StabMode.PREVIEW -> { eis = 1; ois = hasOis }
            StabMode.OIS -> ois = true
            StabMode.SOFTWARE -> {}
        }
        eis?.let { ext.setCaptureRequestOption(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE, it) }
        if (ois) ext.setCaptureRequestOption(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE, 1)
    }

    fun stabHint(): String = when {
        videoQuality == 2 -> "Resolusi 4K sering membatasi EIS di hardware HP; coba FHD."
        videoFps > 30 -> "Frame rate ${videoFps}fps bisa membatasi EIS; coba 30fps."
        else -> "Mode ini tidak diterima kamera HP; coba mode EIS lain di Setelan."
    }

    // ---------- bind kamera ----------
    private fun selector(): CameraSelector {
        val b = CameraSelector.Builder().requireLensFacing(facing)
        activeCamId?.let { id ->
            b.addCameraFilter { infos -> infos.filter { Camera2CameraInfo.from(it).cameraId == id } }
        }
        return b.build()
    }

    private fun viewPort(): ViewPort {
        val rot = previewView.display?.rotation ?: Surface.ROTATION_0
        val r = if (ratio == Ratio.FULL) {
            val w = previewView.width
            val h = previewView.height
            if (w > 0 && h > 0) Rational(w, h) else Rational(9, 16)
        } else Rational(ratio.w, ratio.h)
        return ViewPort.Builder(r, rot).setScaleType(ViewPort.FILL_CENTER).build()
    }

    private fun bindGroup(
        p: ProcessCameraProvider, o: LifecycleOwner, s: CameraSelector, vp: ViewPort, vararg uc: UseCase
    ): Camera {
        val g = UseCaseGroup.Builder().setViewPort(vp)
        uc.forEach { g.addUseCase(it) }
        return p.bindToLifecycle(o, s, g.build())
    }

    /** degrade: 0 = penuh, 1 = tanpa flag stabilisasi & fps tinggi, 2 = tanpa video. */
    fun bind(degrade: Int = 0) {
        val p = provider ?: return
        val o = owner ?: return
        save()
        detect()
        p.unbindAll()
        stabActive = false
        bindCount++

        val sel = selector()
        val sensorAr = if (ratio == Ratio.R9_16 || ratio == Ratio.FULL) AspectRatio.RATIO_16_9 else AspectRatio.RATIO_4_3

        val wantPreviewStab = degrade == 0 && stabOn && Build.VERSION.SDK_INT >= 33 &&
            (stabMode == StabMode.PREVIEW || (stabMode == StabMode.AUTO && 2 in stabModes))
        val wantVideoStab = degrade == 0 && stabOn && !wantPreviewStab &&
            (stabMode == StabMode.EIS || stabMode == StabMode.PREVIEW || (stabMode == StabMode.AUTO && hasEis))

        val pb = Preview.Builder().setTargetAspectRatio(sensorAr)
        applyStab(pb, wantPreviewStab)
        if (wantPreviewStab) pb.setPreviewStabilizationEnabled(true)
        val preview = pb.build().also { it.setSurfaceProvider(previewView.surfaceProvider) }
        val ic = ImageCapture.Builder()
            .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
            .setTargetAspectRatio(sensorAr).build()
        imageCapture = ic
        videoCapture = null

        val bokehSel = try {
            extMgr?.takeIf { it.isExtensionAvailable(sel, ExtensionMode.BOKEH) }
                ?.getExtensionEnabledCameraSelector(sel, ExtensionMode.BOKEH)
        } catch (e: Exception) { null }
        bokehAvailable = bokehSel != null
        val vp = viewPort()

        try {
            if (mode == Mode.CINEMATIC && bokehSel != null) {
                camera = bindGroup(p, o, bokehSel, vp, preview, ic)
            } else {
                if (mode == Mode.CINEMATIC) message = "Bokeh tidak didukung di HP ini"
                if (degrade >= 2) {
                    camera = bindGroup(p, o, sel, vp, preview, ic)
                } else {
                    val q = when (videoQuality) { 0 -> Quality.HD; 2 -> Quality.UHD; else -> Quality.FHD }
                    val rec = Recorder.Builder()
                        .setQualitySelector(QualitySelector.from(q, FallbackStrategy.lowerQualityOrHigherThan(Quality.SD)))
                        .build()
                    val vb = VideoCapture.Builder(rec)
                    if (wantVideoStab) vb.setVideoStabilizationEnabled(true)
                    if (degrade == 0 && videoFps > 30) vb.setTargetFrameRate(Range(videoFps, videoFps))
                    val vc = vb.build()
                    camera = bindGroup(p, o, sel, vp, preview, ic, vc)
                    videoCapture = vc
                }
            }
            camera?.cameraInfo?.zoomState?.observe(o) { zs ->
                minZ = zs.minZoomRatio; maxZ = zs.maxZoomRatio; zoom = zs.zoomRatio
                if (activeCamId == null) { defMinZ = zs.minZoomRatio; defMaxZ = zs.maxZoomRatio }
            }
            camera?.cameraInfo?.exposureState?.let { es ->
                expMin = es.exposureCompensationRange.lower
                expMax = es.exposureCompensationRange.upper
                expStep = es.exposureCompensationStep.toFloat()
                if (es.isExposureCompensationSupported)
                    camera?.cameraControl?.setExposureCompensationIndex(exposureIndex.coerceIn(expMin, expMax))
            }
        } catch (e: Exception) {
            when {
                activeCamId != null -> {
                    message = "Camera ID $activeCamId tidak bisa dibuka: ${e.message?.take(80)}"
                    activeCamId = null
                    bind()
                }
                degrade == 0 && (wantPreviewStab || wantVideoStab || videoFps > 30) -> {
                    message = "Kombinasi ${listOf("720p", "1080p", "4K")[videoQuality]} • ${videoFps}fps + stabilisasi " +
                        "dibatasi hardware HP. Memakai pengaturan aman."
                    bind(1)
                }
                degrade < 2 -> bind(2)
                else -> message = "Gagal membuka kamera: ${e.message}"
            }
        }
    }

    fun setExposure(i: Int) {
        exposureIndex = i.coerceIn(expMin, expMax)
        try { camera?.cameraControl?.setExposureCompensationIndex(exposureIndex) } catch (_: Exception) {}
    }

    fun expLabel(): String {
        val v = exposureIndex * expStep
        return (if (v > 0.04f) "+" else "") + String.format(Locale.US, "%.1f", if (abs(v) < 0.04f) 0f else v)
    }

    fun useCamera(id: String?) { activeCamId = id; bind() }

    fun addLens(label: String, id: String, front: Boolean) {
        val l = label.replace(";", "").replace("|", "")
        val i = id.replace(";", "").replace("|", "")
        if (l.isBlank() || i.isBlank()) return
        customLenses.removeAll { it.id == i && it.front == front }
        customLenses.add(CustomLens(l, i, front))
        save()
    }

    fun removeLens(l: CustomLens) {
        customLenses.remove(l)
        if (activeCamId == l.id) useCamera(null)
        save()
    }

    fun flip() {
        facing = if (facing == CameraSelector.LENS_FACING_BACK)
            CameraSelector.LENS_FACING_FRONT else CameraSelector.LENS_FACING_BACK
        activeCamId = null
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
        // animasi pada skala logaritmik + pegas ala iOS agar perpindahan FOV terasa merata
        Animatable(ln(zoom.coerceAtLeast(0.01f))).animateTo(
            ln(target),
            spring(dampingRatio = Spring.DampingRatioLowBouncy, stiffness = Spring.StiffnessMediumLow)
        ) {
            try { camera?.cameraControl?.setZoomRatio(exp(value).coerceIn(minZ, maxZ)) } catch (_: Exception) {}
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
        val on = longArrayOf(450L, 280L, 120L)[flashSpeed.coerceIn(0, 2)]
        val off = longArrayOf(350L, 220L, 90L)[flashSpeed.coerceIn(0, 2)]
        if (facing == CameraSelector.LENS_FACING_BACK && hasFlash) {
            repeat(3) {
                camera?.cameraControl?.enableTorch(true); delay(on)
                camera?.cameraControl?.enableTorch(false); delay(off)
            }
        } else {
            repeat(2) { screenFlash = true; delay(on); screenFlash = false; delay(off) }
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
            liveRec = startRec(name, audio = true)
            delay(700)   // beta: belum ada pre-roll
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
            if (ev is VideoRecordEvent.Finalize && !ev.hasError() && !name.startsWith("LIVE_"))
                lastUri = ev.outputResults.outputUri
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
