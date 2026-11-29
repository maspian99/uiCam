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

enum class Mode(val label: String) {
    SLOMO("SLO-MO"), CINEMATIC("SINEMATIK"), VIDEO("VIDEO"), PHOTO("FOTO"), PORTRAIT("POTRET");

    val isVideo: Boolean get() = this == SLOMO || this == CINEMATIC || this == VIDEO
}

enum class FlashMode { OFF, AUTO, ON }

enum class Ratio(val label: String, val w: Int, val h: Int) {
    FULL("Penuh", 0, 0), R9_16("16:9", 9, 16), R3_4("4:3", 3, 4), R1_1("1:1", 1, 1), R2_3("3:2", 2, 3)
}

/** Tingkat stabilizer di top bar: mati / EIS hardware / Hybrid Gyro-EIS. */
enum class StabLevel(val label: String) { OFF("Mati"), EIS("EIS"), GYRO("GYRO+") }

/** Strategi hardware (lanjutan, di Setelan). */
enum class StabMode(val label: String) {
    AUTO("Otomatis"), EIS("EIS video"), PREVIEW("EIS preview"), OIS("OIS saja")
}

data class CustomLens(val label: String, val id: String, val front: Boolean)
data class UltraInfo(val id: String, val openable: Boolean, val parent: String?, val ratio: Float)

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
    var activeCamId by mutableStateOf<String?>(null)        // Jalur B: ID kamera terpisah
    var physicalOverride by mutableStateOf<String?>(null)   // Jalur C: physical camera di logical camera
    var mode by mutableStateOf(Mode.PHOTO)
    var flash by mutableStateOf(FlashMode.OFF)
    var live by mutableStateOf(false)
    var stabLevel by mutableStateOf(StabLevel.OFF)
    var stabMode by mutableStateOf(StabMode.AUTO)
    var gyroInvert by mutableStateOf(false)
    var grid by mutableStateOf(true)
    var levelOn by mutableStateOf(true)
    var timer by mutableIntStateOf(0)
    var ratio by mutableStateOf(Ratio.FULL)
    var mirrorFront by mutableStateOf(true)
    var videoQuality by mutableIntStateOf(1)     // 0=HD 1=FHD 2=4K
    var videoFps by mutableIntStateOf(30)
    var flashSpeed by mutableIntStateOf(1)       // 0 pelan, 1 sedang, 2 cepat
    var zoom by mutableFloatStateOf(1f)
    var minZ by mutableFloatStateOf(1f)
    var maxZ by mutableFloatStateOf(1f)
    var defMinZ by mutableFloatStateOf(1f)
    var defMaxZ by mutableFloatStateOf(1f)
    var exposureIndex by mutableIntStateOf(0)
    var expMin by mutableIntStateOf(0)
    var expMax by mutableIntStateOf(0)
    var expStep by mutableFloatStateOf(0f)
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
    var teleRatio by mutableStateOf<Float?>(null)
    var ultra by mutableStateOf<UltraInfo?>(null)
    var lensDump by mutableStateOf("")
    var bokehAvailable by mutableStateOf(false)
    var liveAvailable by mutableStateOf(true)

    val hardwareStab get() = hasOis || hasEis
    val stabOn get() = stabLevel != StabLevel.OFF
    val gyroOn get() = stabLevel == StabLevel.GYRO
    val stabLabel get() = if (hardwareStab) "Stabilizer+" else "Stabilizer"
    val effectiveFps get() = if (mode == Mode.SLOMO) 60 else videoFps
    val onUltra: Boolean
        get() = physicalOverride != null ||
            (activeCamId != null && activeCamId == ultra?.id) ||
            (activeCamId == null && zoom < 0.95f)

    init { load() }

    // ---------- simpan / muat setelan ----------
    private fun load() {
        ratio = Ratio.values().getOrElse(prefs.getInt("ratio", 0)) { Ratio.FULL }
        stabMode = StabMode.values().getOrElse(prefs.getInt("stabMode", 0)) { StabMode.AUTO }
        stabLevel = StabLevel.values().getOrElse(prefs.getInt("stabLevel", 0)) { StabLevel.OFF }
        gyroInvert = prefs.getBoolean("gyroInvert", false)
        grid = prefs.getBoolean("grid", true)
        levelOn = prefs.getBoolean("level", true)
        mirrorFront = prefs.getBoolean("mirror", true)
        timer = prefs.getInt("timer", 0)
        videoQuality = prefs.getInt("vq", 1)
        videoFps = prefs.getInt("fps", 30)
        flashSpeed = prefs.getInt("flashSpeed", 1)
        live = prefs.getBoolean("live", false)
        prefs.getString("lenses", "")?.split(";")?.filter { it.isNotBlank() }?.forEach {
            val p = it.split("|")
            if (p.size == 3) customLenses.add(CustomLens(p[0], p[1], p[2] == "F"))
        }
    }

    fun save() {
        prefs.edit()
            .putInt("ratio", ratio.ordinal).putInt("stabMode", stabMode.ordinal)
            .putInt("stabLevel", stabLevel.ordinal).putBoolean("gyroInvert", gyroInvert)
            .putBoolean("grid", grid).putBoolean("level", levelOn).putBoolean("mirror", mirrorFront)
            .putInt("timer", timer).putInt("vq", videoQuality).putInt("fps", videoFps)
            .putInt("flashSpeed", flashSpeed).putBoolean("live", live)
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

    // ---------- pemindaian kamera ----------
    private fun chars(cm: CameraManager, id: String) = cm.getCameraCharacteristics(id)

    private fun focalOf(c: CameraCharacteristics): Float? =
        c.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.firstOrNull()

    private fun eqOf(c: CameraCharacteristics): Float? {
        val fl = focalOf(c)
        val w = c.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)?.width
        return if (fl != null && w != null && w > 0f) fl * 36f / w else null
    }

    private class Lens(val id: String, var openable: Boolean, var parent: String?, val focal: Float?, val eq: Float?)

    /** Pindai SEMUA sensor belakang: cameraIdList + getPhysicalCameraIds(). Focal length terpendek = ultrawide. */
    private fun scanBack(cm: CameraManager, defId: String) {
        val map = LinkedHashMap<String, Lens>()
        val back = cm.cameraIdList.filter {
            try { chars(cm, it).get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK } catch (e: Exception) { false }
        }
        for (id in back) {
            val c = chars(cm, id)
            map[id] = Lens(id, true, null, focalOf(c), eqOf(c))
        }
        if (Build.VERSION.SDK_INT >= 28) {
            for (id in back) {
                try {
                    for (pid in chars(cm, id).physicalCameraIds) {
                        val ex = map[pid]
                        if (ex != null) { if (pid != id) ex.parent = id }
                        else {
                            val c = chars(cm, pid)
                            map[pid] = Lens(pid, false, id, focalOf(c), eqOf(c))
                        }
                    }
                } catch (_: Exception) {}
            }
        }
        lensDump = map.values.joinToString("\n") {
            "ID ${it.id}: ${it.focal?.let { f -> String.format(Locale.US, "%.2f", f) } ?: "?"}mm" +
                (it.eq?.let { e -> " (eq ${e.roundToInt()}mm)" } ?: "") +
                if (!it.openable) " [fisik di ${it.parent}]" else ""
        }
        val mainL = map[defId]
        val mainFocal = mainL?.focal
        val cand = map.values.filter { it.id != defId && it.focal != null }.minByOrNull { it.focal!! }
        ultra = null
        if (cand != null && (mainFocal == null || cand.focal!! < mainFocal * 0.85f)) {
            val ce = cand.eq
            val me = mainL?.eq
            val r = if (ce != null && me != null) (ce / me).coerceIn(0.4f, 0.9f) else 0.6f
            ultra = UltraInfo(cand.id, cand.openable, cand.parent, r)
        }
        teleRatio = null
        val mainEq = mainL?.eq
        val maxEq = map.values.mapNotNull { it.eq }.maxOrNull()
        if (mainEq != null && maxEq != null && maxEq / mainEq >= 1.8f) teleRatio = ((maxEq / mainEq) * 2).roundToInt() / 2f
    }

    private fun detect() {
        val cm = ctx.getSystemService(Context.CAMERA_SERVICE) as CameraManager
        val want = if (facing == CameraSelector.LENS_FACING_BACK)
            CameraCharacteristics.LENS_FACING_BACK else CameraCharacteristics.LENS_FACING_FRONT
        val defId = cm.cameraIdList.firstOrNull {
            chars(cm, it).get(CameraCharacteristics.LENS_FACING) == want
        } ?: return
        val ch = chars(cm, activeCamId ?: defId)
        stabModes = ch.get(CameraCharacteristics.CONTROL_AVAILABLE_VIDEO_STABILIZATION_MODES)?.toList() ?: emptyList()
        hasEis = 1 in stabModes
        hasOis = ch.get(CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION)?.contains(1) == true
        hasFlash = chars(cm, defId).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
        if (want == CameraCharacteristics.LENS_FACING_BACK) {
            try { scanBack(cm, defId) } catch (_: Exception) {}
        } else { ultra = null; teleRatio = null; lensDump = "" }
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

    fun stabHint(): String = when {
        videoQuality == 2 -> "Resolusi 4K sering membatasi EIS di hardware HP; coba FHD."
        effectiveFps > 30 -> "Frame rate ${effectiveFps}fps bisa membatasi EIS; coba 30fps."
        else -> "Mode ini tidak diterima kamera HP; coba mode hardware lain di Setelan."
    }

    /** Interop Camera2: EIS + OIS eksplisit. Flag CameraX diatur terpisah di bind(). */
    private fun applyStab(pb: Preview.Builder, previewStab: Boolean) {
        val ext = Camera2Interop.Extender(pb)
        ext.setSessionCaptureCallback(diagCb)
        if (!stabOn) return
        val forceEis = stabMode == StabMode.EIS || stabMode == StabMode.PREVIEW
        val eis = if (!previewStab && stabMode != StabMode.OIS && (hasEis || forceEis)) 1 else null
        val ois = hasOis || stabMode == StabMode.OIS
        eis?.let { ext.setCaptureRequestOption(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE, it) }
        if (ois) ext.setCaptureRequestOption(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE, 1)
    }

    /** Jalur C: arahkan stream ke physical camera di dalam kamera logis (API 28+). */
    private fun setPhysicalId(ext: Any, id: String): Boolean = try {
        ext.javaClass.getMethod("setPhysicalCameraId", String::class.java).invoke(ext, id)
        true
    } catch (e: Throwable) { false }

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

    private fun qualitySelector(): QualitySelector {
        val order = when (videoQuality) {
            0 -> listOf(Quality.HD, Quality.SD)
            2 -> listOf(Quality.UHD, Quality.FHD, Quality.HD)
            else -> listOf(Quality.FHD, Quality.HD)
        }
        return QualitySelector.fromOrderedList(order, FallbackStrategy.lowerQualityOrHigherThan(Quality.SD))
    }

    /**
     * Foto/Potret  -> Preview + ImageCapture (+ VideoCapture hanya bila Live aktif, dengan fallback).
     * Video/Sinematik/Slo-mo -> unbindAll lalu HANYA Preview + VideoCapture.
     * degrade: 0 penuh, 1 satu jenis stabilisasi & fps aman, 2 tanpa stabilisasi.
     * Mengembalikan true bila kamera berhasil di-bind.
     */
    fun bind(degrade: Int = 0): Boolean {
        val p = provider ?: return false
        val o = owner ?: return false
        save()
        detect()
        p.unbindAll()
        stabActive = false
        bindCount++
        imageCapture = null
        videoCapture = null
        liveAvailable = true

        val sel = selector()
        val sensorAr = if (ratio == Ratio.R9_16 || ratio == Ratio.FULL) AspectRatio.RATIO_16_9 else AspectRatio.RATIO_4_3
        val hw = stabOn
        val forcedPrev = stabMode == StabMode.PREVIEW
        val prevOk = Build.VERSION.SDK_INT >= 33 && (stabMode == StabMode.AUTO || forcedPrev) && (2 in stabModes || forcedPrev)
        val vidOk = hasEis || stabMode == StabMode.EIS || forcedPrev
        val usePrevStab = degrade <= 1 && hw && prevOk
        val useVidStab = mode.isVideo && hw && vidOk && (degrade == 0 || (degrade == 1 && !prevOk))

        val pb = Preview.Builder().setTargetAspectRatio(sensorAr)
        applyStab(pb, usePrevStab)
        if (usePrevStab) pb.setPreviewStabilizationEnabled(true)
        physicalOverride?.let { setPhysicalId(Camera2Interop.Extender(pb), it) }
        val preview = pb.build().also { it.setSurfaceProvider(previewView.surfaceProvider) }
        val vp = viewPort()

        fun makeVideo(fps: Int, stab: Boolean): VideoCapture<Recorder> {
            val rec = Recorder.Builder().setQualitySelector(qualitySelector()).build()
            val vb = VideoCapture.Builder(rec)
            if (stab) vb.setVideoStabilizationEnabled(true)
            if (fps > 30) vb.setTargetFrameRate(Range(fps, fps))
            physicalOverride?.let { setPhysicalId(Camera2Interop.Extender(vb), it) }
            return vb.build()
        }

        fun makePhoto(): ImageCapture {
            val ib = ImageCapture.Builder()
                .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                .setTargetAspectRatio(sensorAr)
            physicalOverride?.let { setPhysicalId(Camera2Interop.Extender(ib), it) }
            return ib.build()
        }

        try {
            if (mode.isVideo) {
                // MODE VIDEO: hanya Preview + VideoCapture
                val fps = if (degrade == 0) effectiveFps else 30
                val vc = makeVideo(fps, useVidStab)
                camera = bindGroup(p, o, sel, vp, preview, vc)
                videoCapture = vc
            } else {
                val ic = makePhoto()
                imageCapture = ic
                val bokehSel = try {
                    extMgr?.takeIf { it.isExtensionAvailable(sel, ExtensionMode.BOKEH) }
                        ?.getExtensionEnabledCameraSelector(sel, ExtensionMode.BOKEH)
                } catch (e: Exception) { null }
                bokehAvailable = bokehSel != null
                if (mode == Mode.PORTRAIT && bokehSel != null) {
                    camera = bindGroup(p, o, bokehSel, vp, preview, ic)
                } else {
                    if (mode == Mode.PORTRAIT) message = "Bokeh potret tidak didukung di HP ini"
                    if (live && degrade < 2) {
                        try {
                            val vc = makeVideo(30, false)
                            camera = bindGroup(p, o, sel, vp, preview, ic, vc)
                            videoCapture = vc
                        } catch (e: Exception) {
                            p.unbindAll()
                            liveAvailable = false
                            message = "Live Photo tidak didukung bersama foto di HP ini; foto biasa dipakai."
                            camera = bindGroup(p, o, sel, vp, preview, makePhoto().also { imageCapture = it })
                        }
                    } else {
                        camera = bindGroup(p, o, sel, vp, preview, ic)
                    }
                }
            }
            camera?.cameraInfo?.zoomState?.observe(o) { zs ->
                minZ = zs.minZoomRatio; maxZ = zs.maxZoomRatio; zoom = zs.zoomRatio
                if (activeCamId == null && physicalOverride == null) { defMinZ = zs.minZoomRatio; defMaxZ = zs.maxZoomRatio }
            }
            camera?.cameraInfo?.exposureState?.let { es ->
                expMin = es.exposureCompensationRange.lower
                expMax = es.exposureCompensationRange.upper
                expStep = es.exposureCompensationStep.toFloat()
                if (es.isExposureCompensationSupported)
                    camera?.cameraControl?.setExposureCompensationIndex(exposureIndex.coerceIn(expMin, expMax))
            }
            if (degrade > 0 && message == null)
                message = "Kombinasi ${listOf("720p", "1080p", "4K")[videoQuality]} • ${effectiveFps}fps + stabilisasi " +
                    "dibatasi hardware HP. Memakai pengaturan aman."
            return true
        } catch (e: Exception) {
            return when {
                activeCamId != null || physicalOverride != null -> {
                    message = "Kamera pilihan ditolak sistem: ${e.message?.take(90)}"
                    false
                }
                degrade == 0 -> bind(1)
                degrade == 1 -> bind(2)
                else -> {
                    message = "Gagal membuka kamera: ${e.message?.take(120)}"
                    false
                }
            }
        }
    }

    // ---------- lensa: Jalur A / B / C ----------
    fun switchToMain() {
        if (activeCamId != null || physicalOverride != null) {
            activeCamId = null
            physicalOverride = null
            bind()
        }
    }

    fun useCamera(id: String?) {
        physicalOverride = null
        activeCamId = id
        if (!bind() && id != null) { activeCamId = null; bind() }
    }

    /** Jalur A (zoom logis) -> Jalur B (Camera ID) -> Jalur C (physical camera). Selalu memberi diagnostik bila gagal. */
    suspend fun switchToUltrawide() {
        // Jalur A
        if (activeCamId == null && physicalOverride == null && defMinZ < 0.99f) {
            smoothZoomTo(defMinZ)
            return
        }
        if (activeCamId != null || physicalOverride != null) {
            activeCamId = null; physicalOverride = null; bind(); delay(350)
            if (defMinZ < 0.99f) { smoothZoomTo(defMinZ); return }
        }
        val u = ultra
        if (u == null) {
            message = "Ultrawide tidak terdeteksi. Kamera yang terbaca:\n$lensDump"
            return
        }
        // Jalur B
        if (u.openable) {
            activeCamId = u.id
            if (bind()) { zoom = 1f; return }
            activeCamId = null
        }
        // Jalur C
        if (Build.VERSION.SDK_INT >= 28) {
            val logical = u.parent ?: ""
            if (logical.isNotEmpty() || !u.openable) {
                physicalOverride = u.id
                if (bind()) return
                physicalOverride = null
            }
        }
        bind()
        message = "Semua jalur ultrawide ditolak HP/vendor. Kamera yang terbaca:\n$lensDump"
    }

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
        physicalOverride = null
        bind()
    }

    fun selectMode(m: Mode) {
        if (recordingNow || m == mode) return
        mode = m
        bind()   // set use case berbeda per mode: foto = Preview+ImageCapture, video = Preview+VideoCapture
    }

    fun cycleStab() {
        stabLevel = StabLevel.values()[(stabLevel.ordinal + 1) % StabLevel.values().size]
        bind()
    }

    // ---------- zoom, fokus, eksposur ----------
    suspend fun smoothZoomTo(t: Float) {
        val target = t.coerceIn(minZ, maxZ)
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

    fun setExposure(i: Int) {
        exposureIndex = i.coerceIn(expMin, expMax)
        try { camera?.cameraControl?.setExposureCompensationIndex(exposureIndex) } catch (_: Exception) {}
    }

    fun expLabel(): String {
        val v = exposureIndex * expStep
        return (if (v > 0.04f) "+" else "") + String.format(Locale.US, "%.1f", if (abs(v) < 0.04f) 0f else v)
    }

    // ---------- shutter ----------
    suspend fun shutter() {
        if (recordingNow) { stopVideo(); return }
        if (mode.isVideo) {
            if (videoCapture == null) {
                message = "Video tidak bisa dibuka di kamera ini. Coba kualitas 1080p/30fps atau kamera utama."
                return
            }
            startVideo(); return
        }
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
        val ic = imageCapture ?: run { message = "Kamera foto belum siap"; return }
        val back = facing == CameraSelector.LENS_FACING_BACK
        if (flash == FlashMode.ON) blinkFlash()
        ic.flashMode = when {
            !back || !hasFlash -> ImageCapture.FLASH_MODE_OFF
            flash == FlashMode.ON -> ImageCapture.FLASH_MODE_ON
            flash == FlashMode.AUTO -> ImageCapture.FLASH_MODE_AUTO
            else -> ImageCapture.FLASH_MODE_OFF
        }
        if (!back && flash == FlashMode.ON) screenFlash = true

        val isLive = live && videoCapture != null
        val name = (if (isLive) "LIVE_" else "IMG_") + stamp()
        var liveRec: Recording? = null
        if (isLive) {
            liveRec = startRec(name, audio = true)
            delay(700)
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
            put(MediaStore.Video.Media.DISPLAY_NAME, "$name.mp4")
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            if (Build.VERSION.SDK_INT >= 29) put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/uiCam")
        }
        val out = MediaStoreOutputOptions.Builder(ctx.contentResolver, MediaStore.Video.Media.EXTERNAL_CONTENT_URI)
            .setContentValues(cv).build()
        return try {
            var pr = vc.output.prepareRecording(ctx, out)
            val micOk = ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED
            if (audio && micOk) pr = pr.withAudioEnabled()
            pr.start(main) { ev ->
                if (ev is VideoRecordEvent.Finalize) {
                    if (ev.hasError()) {
                        recordingNow = false
                        message = "Rekaman berhenti (kode ${ev.error}). Coba 1080p/30fps."
                    } else if (!name.startsWith("LIVE_")) lastUri = ev.outputResults.outputUri
                }
            }
        } catch (e: Exception) {
            message = "Gagal memulai rekaman: ${e.message?.take(100)}"
            null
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
