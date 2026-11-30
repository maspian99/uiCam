@file:OptIn(ExperimentalCamera2Interop::class, ExperimentalGetImage::class)

package com.uicam.app

import android.Manifest
import android.annotation.SuppressLint
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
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
import android.view.TextureView
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.AspectRatio
import androidx.camera.core.Camera
import androidx.camera.core.CameraEffect
import androidx.camera.core.CameraSelector
import androidx.camera.core.ExperimentalGetImage
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageAnalysis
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
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.segmentation.Segmentation
import com.google.mlkit.vision.segmentation.Segmenter
import com.google.mlkit.vision.segmentation.selfie.SelfieSegmenterOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.coroutines.resume
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.roundToInt

enum class Mode(val label: String) {
    TIMELAPSE("TIME-LAPSE"), SLOMO("SLO-MO"), CINEMATIC("CINEMATIC"), VIDEO("VIDEO"),
    PHOTO("PHOTO"), PORTRAIT("PORTRAIT"), PANO("PANO");

    val isVideo: Boolean get() = this == SLOMO || this == CINEMATIC || this == VIDEO
}

enum class FlashMode { OFF, AUTO, ON }

enum class Ratio(val label: String, val w: Int, val h: Int) {
    FULL("Penuh", 0, 0), R9_16("16:9", 9, 16), R3_4("4:3", 3, 4), R1_1("1:1", 1, 1), R2_3("3:2", 2, 3)
}

/** Level stabilizer: mati / EIS hardware / Hybrid Gyro-EIS (hardware + software OpenGL). */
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
    /** Sensor gyro tunggal; dipakai pipeline OpenGL (preview + rekaman). */
    val gyro = GyroStab(ctx)

    private val main = ContextCompat.getMainExecutor(ctx)
    private val handler = Handler(Looper.getMainLooper())
    private val prefs = ctx.getSharedPreferences("uicam", Context.MODE_PRIVATE)
    private val analysisExec = Executors.newSingleThreadExecutor()

    private var provider: ProcessCameraProvider? = null
    private var extMgr: ExtensionsManager? = null
    private var owner: LifecycleOwner? = null
    private var camera: Camera? = null
    private var imageCapture: ImageCapture? = null
    private var videoCapture: VideoCapture<Recorder>? = null
    private var recording: Recording? = null
    private var fxProc: GyroSurfaceProcessor? = null
    private var segmenter: Segmenter? = null
    private var swStabNow = false

    // ---------- state UI ----------
    var facing by mutableIntStateOf(CameraSelector.LENS_FACING_BACK)
    var activeCamId by mutableStateOf<String?>(null)        // Jalur B
    var physicalOverride by mutableStateOf<String?>(null)   // Jalur C
    var mode by mutableStateOf(Mode.PHOTO)
    var flash by mutableStateOf(FlashMode.OFF)
    var live by mutableStateOf(false)
    var stabLevel by mutableStateOf(StabLevel.OFF)
    var stabMode by mutableStateOf(StabMode.AUTO)
    var gyroInvert by mutableStateOf(false)
    var fxRotation by mutableIntStateOf(-1)                  // -1 otomatis, 0/90/180/270 manual
    var grid by mutableStateOf(true)
    var levelOn by mutableStateOf(true)
    var timer by mutableIntStateOf(0)
    var ratio by mutableStateOf(Ratio.FULL)
    var mirrorFront by mutableStateOf(true)
    var videoQuality by mutableIntStateOf(1)     // 0=HD 1=FHD 2=4K
    var videoFps by mutableIntStateOf(30)
    var flashSpeed by mutableIntStateOf(1)
    var styleIdx by mutableIntStateOf(0)         // 0 standar, 1 vivid, 2 hangat, 3 dingin, 4 mono, 5 dramatis
    var bokehLevel by mutableIntStateOf(2)       // 0 f/1.4 ... 5 f/16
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

    /** Jalur D: kamera Camera2 langsung (tanpa CameraX) untuk lensa tersembunyi vendor. */
    val directView = TextureView(ctx)
    var directActive by mutableStateOf(false)
    /** true selama sensor fisik berganti; UI memakainya untuk crossfade 120 ms. */
    var lensSwitching by mutableStateOf(false)
    private var direct: DirectCamera? = null
    private var fxFocalEq = 26f
    private var fxTsRealtime = true
    private var torchError: String? = null

    // ---------- kemampuan HP ----------
    var hasOis by mutableStateOf(false)
    var hasEis by mutableStateOf(false)
    var hasFlash by mutableStateOf(false)
    var stabModes by mutableStateOf<List<Int>>(emptyList())
    var stabDiag by mutableStateOf("-")
    var stabActive by mutableStateOf(false)
    var stabPipeline by mutableStateOf("-")      // ringkasan: hardware / OpenGL gyro
    var bindCount by mutableIntStateOf(0)
    var teleRatio by mutableStateOf<Float?>(null)
    var ultra by mutableStateOf<UltraInfo?>(null)
    var lensDump by mutableStateOf("")
    var bokehAvailable by mutableStateOf(false)  // ExtensionMode.BOKEH tersedia
    var bokehSource by mutableStateOf("-")       // "bawaan HP" / "ML Kit" / "-"
    var liveAvailable by mutableStateOf(true)

    val hardwareStab get() = hasOis || hasEis
    val stabOn get() = stabLevel != StabLevel.OFF
    val gyroOn get() = swStabNow
    val stabLabel get() = if (hardwareStab) "Stabilizer+" else "Stabilizer"
    val effectiveFps get() = if (mode == Mode.SLOMO) 60 else videoFps
    val onUltra: Boolean
        get() = directActive || physicalOverride != null ||
            (activeCamId != null && activeCamId == ultra?.id) ||
            (activeCamId == null && zoom < 0.95f)

    companion object {
        val styleNames = listOf("Standar", "Vivid", "Hangat", "Dingin", "Mono", "Dramatis")
        val apertureNames = listOf("f/1.4", "f/2", "f/2.8", "f/4", "f/8", "f/16")
        fun radiusFor(level: Int) = floatArrayOf(0.036f, 0.027f, 0.019f, 0.013f, 0.007f, 0.003f)[level.coerceIn(0, 5)]
    }

    private var tlRunning = false

    init {
        load()
        gyro.invertProvider = { gyroInvert }
        directView.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> direct?.applyTransform(directView) }
    }

    // ---------- simpan / muat setelan ----------
    private fun load() {
        ratio = Ratio.values().getOrElse(prefs.getInt("ratio", 0)) { Ratio.FULL }
        stabMode = StabMode.values().getOrElse(prefs.getInt("stabMode", 0)) { StabMode.AUTO }
        stabLevel = StabLevel.values().getOrElse(prefs.getInt("stabLevel", 0)) { StabLevel.OFF }
        gyroInvert = prefs.getBoolean("gyroInvert", false)
        fxRotation = prefs.getInt("fxRot", -1)
        grid = prefs.getBoolean("grid", true)
        levelOn = prefs.getBoolean("level", true)
        mirrorFront = prefs.getBoolean("mirror", true)
        timer = prefs.getInt("timer", 0)
        videoQuality = prefs.getInt("vq", 1)
        videoFps = prefs.getInt("fps", 30)
        flashSpeed = prefs.getInt("flashSpeed", 1)
        styleIdx = prefs.getInt("style", 0)
        bokehLevel = prefs.getInt("bokeh", 2).coerceIn(0, 5)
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
            .putInt("fxRot", fxRotation)
            .putBoolean("grid", grid).putBoolean("level", levelOn).putBoolean("mirror", mirrorFront)
            .putInt("timer", timer).putInt("vq", videoQuality).putInt("fps", videoFps)
            .putInt("flashSpeed", flashSpeed).putBoolean("live", live)
            .putInt("style", styleIdx).putInt("bokeh", bokehLevel)
            .putString("lenses", customLenses.joinToString(";") {
                "${it.label}|${it.id}|${if (it.front) "F" else "B"}"
            })
            .apply()
    }

    fun cycleFxRotation() {
        fxRotation = when (fxRotation) { -1 -> 0; 0 -> 90; 90 -> 180; 180 -> 270; else -> -1 }
        bind()
    }

    fun start(o: LifecycleOwner) {
        owner = o
        val f = ProcessCameraProvider.getInstance(ctx)
        f.addListener({
            provider = f.get()
            try {
                // ExtensionsManager WAJIB diinisialisasi sebelum bindToLifecycle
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

    private var resumeDirect = false
    fun onPause() {
        gyro.stop()
        if (directActive) { resumeDirect = true; closeDirect() }
    }
    fun onResume() {
        if (resumeDirect) { resumeDirect = false; bind() }
        else if (swStabNow) gyro.start()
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

    private class Lens(
        val id: String, var openable: Boolean, var parent: String?, val focal: Float?, val eq: Float?,
        val hidden: Boolean = false
    )

    /**
     * Pindai SEMUA sensor belakang: cameraIdList + getPhysicalCameraIds() + probe ID tersembunyi 0..31.
     * Focal length terpendek = ultrawide. "openable" = bisa di-bind CameraX (availableCameraInfos).
     */
    private fun scanBack(cm: CameraManager, defId: String) {
        val xIds: Set<String> = try {
            provider?.availableCameraInfos?.mapNotNull {
                try { Camera2CameraInfo.from(it).cameraId } catch (e: Exception) { null }
            }?.toSet() ?: emptySet()
        } catch (e: Exception) { emptySet() }

        val map = LinkedHashMap<String, Lens>()
        val listed = cm.cameraIdList.toList()
        val back = listed.filter {
            try { chars(cm, it).get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK } catch (e: Exception) { false }
        }
        for (id in back) {
            val c = chars(cm, id)
            map[id] = Lens(id, xIds.isEmpty() || id in xIds, null, focalOf(c), eqOf(c))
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
        // probe ID yang disembunyikan vendor (karakteristik kadang tetap bisa dibaca)
        for (n in 0..31) {
            val id = n.toString()
            if (id in map || id in listed) continue
            try {
                val c = chars(cm, id)
                if (c.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK)
                    map[id] = Lens(id, false, null, focalOf(c), eqOf(c), hidden = true)
            } catch (_: Exception) {}
        }

        lensDump = map.values.joinToString("\n") {
            "ID ${it.id}: ${it.focal?.let { f -> String.format(Locale.US, "%.2f", f) } ?: "?"}mm" +
                (it.eq?.let { e -> " (eq ${e.roundToInt()}mm)" } ?: "") +
                (if (it.hidden) " [tersembunyi]" else if (!it.openable) " [fisik${it.parent?.let { p -> " di $p" } ?: ""}]" else "")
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
        fxFocalEq = eqOf(ch) ?: 26f
        fxTsRealtime = ch.get(CameraCharacteristics.SENSOR_INFO_TIMESTAMP_SOURCE) ==
            CameraCharacteristics.SENSOR_INFO_TIMESTAMP_SOURCE_REALTIME
        stabModes = ch.get(CameraCharacteristics.CONTROL_AVAILABLE_VIDEO_STABILIZATION_MODES)?.toList() ?: emptyList()
        hasEis = 1 in stabModes
        hasOis = ch.get(CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION)?.contains(1) == true
        hasFlash = chars(cm, defId).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
        if (want == CameraCharacteristics.LENS_FACING_BACK) {
            try { scanBack(cm, defId) } catch (_: Exception) {}
        } else { ultra = null; teleRatio = null; lensDump = "" }
    }

    // ---------- stabilizer hardware ----------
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

    /** Jalur C: arahkan stream ke physical camera di dalam kamera logis (refleksi; API 28+). */
    private fun setPhysicalId(target: Any, id: String): Boolean = try {
        target.javaClass.getMethod("setPhysicalCameraId", String::class.java).invoke(target, id)
        true
    } catch (e: Throwable) { false }

    // ---------- bind kamera ----------
    private fun selector(): CameraSelector {
        val b = CameraSelector.Builder().requireLensFacing(facing)
        activeCamId?.let { id ->
            b.addCameraFilter { infos -> infos.filter { Camera2CameraInfo.from(it).cameraId == id } }
        }
        physicalOverride?.let { setPhysicalId(b, it) }   // jika versi CameraX menyediakan di CameraSelector.Builder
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
        p: ProcessCameraProvider, o: LifecycleOwner, s: CameraSelector, vp: ViewPort,
        effect: CameraEffect?, vararg uc: UseCase
    ): Camera {
        val g = UseCaseGroup.Builder().setViewPort(vp)
        uc.forEach { g.addUseCase(it) }
        effect?.let { g.addEffect(it) }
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

    private fun releaseFx() {
        fxProc?.release(); fxProc = null
        try { segmenter?.close() } catch (_: Exception) {}
        segmenter = null
    }

    /**
     * Foto            -> Preview + ImageCapture (+ VideoCapture hanya bila Live aktif, dengan fallback).
     * Potret          -> bokeh bawaan HP (Extensions) bila ada; jika tidak: Preview + ImageAnalysis (ML Kit) + efek OpenGL.
     * Video/Slo-mo    -> HANYA Preview + VideoCapture (tanpa ImageCapture/ImageAnalysis).
     * Sinematik       -> Preview + VideoCapture + ImageAnalysis (ML Kit bokeh direkam ke .mp4).
     * Efek OpenGL (GyroEffect) menstabilkan frame yang masuk ke Preview DAN Recorder.
     *
     * degrade: 0 penuh | 1 satu flag stabilisasi hardware | 2 tanpa flag hardware | 3 tanpa efek GL
     *          | 4 minimal. Mengembalikan true bila kamera berhasil di-bind.
     */
    fun bind(degrade: Int = 0): Boolean {
        val p = provider ?: return false
        val o = owner ?: return false
        save()
        closeDirect()
        detect()
        p.unbindAll()
        releaseFx()
        stabActive = false
        bindCount++
        imageCapture = null
        videoCapture = null
        liveAvailable = true
        bokehSource = "-"
        stabPipeline = "-"
        swStabNow = false

        val sel = selector()
        val sensorAr = if (ratio == Ratio.R9_16 || ratio == Ratio.FULL) AspectRatio.RATIO_16_9 else AspectRatio.RATIO_4_3
        val front = facing == CameraSelector.LENS_FACING_FRONT

        // --- stabilisasi hardware ---
        val hw = stabOn
        val forcedPrev = stabMode == StabMode.PREVIEW
        val prevOk = Build.VERSION.SDK_INT >= 33 && (stabMode == StabMode.AUTO || forcedPrev) && (2 in stabModes || forcedPrev)
        val vidOk = hasEis || stabMode == StabMode.EIS || forcedPrev
        val usePrevStab = degrade <= 1 && hw && prevOk
        val useVidStab = mode.isVideo && hw && vidOk && (degrade == 0 || (degrade == 1 && !prevOk))

        // --- stabilisasi software (OpenGL gyro) ---
        val swStab = degrade <= 2 && gyro.available &&
            (stabLevel == StabLevel.GYRO || (stabLevel == StabLevel.EIS && !hardwareStab))

        // --- bokeh ---
        val bokehSel = try {
            extMgr?.takeIf { it.isExtensionAvailable(sel, ExtensionMode.BOKEH) }
                ?.getExtensionEnabledCameraSelector(sel, ExtensionMode.BOKEH)
        } catch (e: Exception) { null }
        bokehAvailable = bokehSel != null
        val extBokeh = mode == Mode.PORTRAIT && bokehSel != null && degrade <= 3
        val softBokeh = degrade <= 2 && !extBokeh && (mode == Mode.CINEMATIC || mode == Mode.PORTRAIT)
        val needFx = swStab || softBokeh || (styleIdx != 0 && !extBokeh)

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

        fun makeFx(withVideo: Boolean): GyroEffect? {
            if (!needFx) return null
            fxProc?.release()
            val proc = GyroSurfaceProcessor(gyro, front, swStab, softBokeh, fxRotation, fxFocalEq, fxTsRealtime) { zoom }
            fxProc = proc
            proc.blurRadius = radiusFor(bokehLevel)
            proc.setStyle(styleMatrix(styleIdx))
            val targets = CameraEffect.PREVIEW or (if (withVideo) CameraEffect.VIDEO_CAPTURE else 0)
            return GyroEffect(targets, proc)
        }

        fun makeAnalysis(): ImageAnalysis {
            val ia = ImageAnalysis.Builder()
                .setTargetAspectRatio(sensorAr)
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .build()
            val seg = Segmentation.getClient(
                SelfieSegmenterOptions.Builder()
                    .setDetectorMode(SelfieSegmenterOptions.STREAM_MODE)
                    .enableRawSizeMask().build()
            )
            segmenter = seg
            ia.setAnalyzer(analysisExec) { proxy ->
                val mi = proxy.image
                if (mi == null) proxy.close()
                else {
                    val img = InputImage.fromMediaImage(mi, proxy.imageInfo.rotationDegrees)
                    seg.process(img)
                        .addOnSuccessListener { mask ->
                            try {
                                val w = mask.width
                                val h = mask.height
                                val buf = mask.buffer
                                buf.rewind()
                                val fb = buf.asFloatBuffer()
                                val bytes = ByteArray(w * h)
                                for (i in 0 until w * h) bytes[i] = (fb.get(i) * 255f).toInt().coerceIn(0, 255).toByte()
                                fxProc?.setMask(bytes, w, h)
                            } catch (_: Exception) {}
                        }
                        .addOnCompleteListener { proxy.close() }
                }
            }
            return ia
        }

        try {
            if (mode.isVideo) {
                // VIDEO: hanya Preview + VideoCapture (+ ImageAnalysis khusus Sinematik/bokeh)
                val fps = if (degrade == 0) effectiveFps else 30
                val vc = makeVideo(fps, useVidStab)
                camera = if (softBokeh) {
                    bindGroup(p, o, sel, vp, makeFx(true), preview, vc, makeAnalysis())
                } else {
                    bindGroup(p, o, sel, vp, makeFx(true), preview, vc)
                }
                videoCapture = vc
            } else if (mode == Mode.PORTRAIT && extBokeh) {
                val ic = makePhoto(); imageCapture = ic
                camera = bindGroup(p, o, bokehSel!!, vp, null, preview, ic)
            } else if (mode == Mode.PORTRAIT) {
                // fallback bokeh ML Kit: foto diambil dari frame hasil render OpenGL (snapshot)
                camera = bindGroup(p, o, sel, vp, makeFx(false), preview, makeAnalysis())
            } else {
                val ic = makePhoto(); imageCapture = ic
                if (live && mode == Mode.PHOTO && degrade < 3) {
                    try {
                        val vc = makeVideo(30, false)
                        camera = bindGroup(p, o, sel, vp, makeFx(true), preview, ic, vc)
                        videoCapture = vc
                    } catch (e: Exception) {
                        p.unbindAll(); releaseFx()
                        liveAvailable = false
                        message = "Live Photo tidak didukung bersama foto di HP ini; foto biasa dipakai."
                        val ic2 = makePhoto(); imageCapture = ic2
                        camera = bindGroup(p, o, sel, vp, makeFx(false), preview, ic2)
                    }
                } else {
                    camera = bindGroup(p, o, sel, vp, makeFx(false), preview, ic)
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

            camera?.cameraInfo?.let { hasFlash = it.hasFlashUnit() }
            if (stabLevel == StabLevel.EIS && !mode.isVideo && !prevOk && !swStab && message == null)
                message = "EIS hardware HP ini hanya bekerja saat MEREKAM VIDEO (mode EIS: ${stabModes.joinToString(",")}). " +
                    "Untuk preview dan foto pakai GYRO+."
            // sensor gyro hanya hidup bila pipeline OpenGL menstabilkan
            swStabNow = swStab && fxProc != null
            if (swStabNow) gyro.start() else gyro.stop()
            bokehSource = when { extBokeh -> "bawaan HP"; softBokeh && fxProc != null -> "ML Kit"; else -> "-" }
            stabPipeline = buildString {
                if (usePrevStab || useVidStab || (hw && (hasEis || hasOis))) append("hardware")
                if (swStabNow) { if (isNotEmpty()) append(" + "); append("OpenGL gyro (preview & rekaman)") }
                if (isEmpty()) append("-")
            }
            if (degrade > 0 && message == null)
                message = "Pengaturan dibatasi hardware HP (tingkat $degrade): stabilisasi/bokeh/fps disederhanakan."
            return true
        } catch (e: Exception) {
            releaseFx()
            return when {
                activeCamId != null || physicalOverride != null -> {
                    message = "Kamera pilihan ditolak sistem: ${e.message?.take(90)}"
                    false
                }
                degrade < 4 -> bind(degrade + 1)
                else -> {
                    message = "Gagal membuka kamera: ${e.message?.take(120)}"
                    false
                }
            }
        }
    }

    // ---------- lensa: Jalur A / B / C ----------
    fun switchToMain() {
        if (directActive || activeCamId != null || physicalOverride != null) {
            lensSwitching = true
            closeDirect()
            activeCamId = null
            physicalOverride = null
            bind()
            handler.postDelayed({ lensSwitching = false }, 250)
        }
    }

    fun useCamera(id: String?) {
        closeDirect()
        physicalOverride = null
        activeCamId = id
        if (!bind() && id != null) { activeCamId = null; bind() }
    }

    /**
     * Jalur A (zoom logis) -> B (Camera ID via CameraX) -> C (physical camera di logical camera)
     * -> D (buka ID langsung lewat Camera2). Tiap jalur diverifikasi: preview harus benar-benar
     * mengalir, kalau tidak jalur dibatalkan (tidak ada lagi layar hitam). Gagal = toast diagnostik.
     */
    suspend fun switchToUltrawide() {
        lensSwitching = true
        try { switchToUltrawideInner() } finally { delay(120); lensSwitching = false }
    }

    private suspend fun switchToUltrawideInner() {
        // Jalur A
        if (!directActive && activeCamId == null && physicalOverride == null && defMinZ < 0.99f) {
            smoothZoomTo(defMinZ)
            return
        }
        if (directActive || activeCamId != null || physicalOverride != null) {
            closeDirect(); activeCamId = null; physicalOverride = null; bind(); delay(350)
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
            if (bind() && awaitStreaming()) { zoom = 1f; return }
            activeCamId = null; bind()
        }
        // Jalur C (hanya bila benar-benar anak fisik dari kamera logis)
        if (Build.VERSION.SDK_INT >= 28 && u.parent != null) {
            physicalOverride = u.id
            if (bind() && awaitStreaming()) return
            physicalOverride = null; bind()
        }
        // Jalur D
        if (openDirect(u.id)) return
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
        closeDirect()
        activeCamId = null
        physicalOverride = null
        bind()
    }

    fun selectMode(m: Mode) {
        if (recordingNow || m == mode) return
        if (m == Mode.PANO) { message = "Mode PANO belum tersedia di versi ini."; return }
        mode = m
        bind()   // use case berbeda per mode
    }

    fun cycleStab() {
        stabLevel = StabLevel.values()[(stabLevel.ordinal + 1) % StabLevel.values().size]
        bind()
    }

    /** Putar kombinasi kualitas + fps: HD30, HD60, FHD30, FHD60, 4K30, 4K60. */
    fun cycleVideoFormat() {
        val cur = videoQuality * 2 + (if (videoFps >= 60) 1 else 0)
        val n = (cur + 1) % 6
        videoQuality = n / 2
        videoFps = if (n % 2 == 1) 60 else 30
        bind()
    }

    fun cycleBokeh() {
        bokehLevel = (bokehLevel + 1) % apertureNames.size
        fxProc?.blurRadius = radiusFor(bokehLevel)
        save()
        when {
            bokehSource == "bawaan HP" -> message = "Bokeh bawaan HP tidak bisa diatur diafragmanya."
            bokehSource != "ML Kit" -> message = "Aperture berlaku di mode PORTRAIT / CINEMATIC (bokeh ML Kit)."
        }
    }

    /** Matriks warna 4x5 (format android.graphics.ColorMatrix) untuk tiap gaya; null = standar. */
    fun styleMatrix(i: Int): FloatArray? {
        fun contrast(c: Float): ColorMatrix {
            val t = (-0.5f * c + 0.5f) * 255f
            return ColorMatrix(floatArrayOf(c, 0f, 0f, 0f, t, 0f, c, 0f, 0f, t, 0f, 0f, c, 0f, t, 0f, 0f, 0f, 1f, 0f))
        }
        return when (i) {
            1 -> ColorMatrix().apply { setSaturation(1.35f); postConcat(contrast(1.08f)) }.array
            2 -> ColorMatrix(floatArrayOf(1.08f, 0f, 0f, 0f, 6f, 0f, 1f, 0f, 0f, 0f, 0f, 0f, 0.9f, 0f, -6f, 0f, 0f, 0f, 1f, 0f)).array
            3 -> ColorMatrix(floatArrayOf(0.92f, 0f, 0f, 0f, -4f, 0f, 1f, 0f, 0f, 0f, 0f, 0f, 1.08f, 0f, 8f, 0f, 0f, 0f, 1f, 0f)).array
            4 -> ColorMatrix().apply { setSaturation(0f) }.array
            5 -> ColorMatrix().apply { setSaturation(0.7f); postConcat(contrast(1.25f)) }.array
            else -> null
        }
    }

    /** Gaya warna: preview + video lewat OpenGL, foto lewat pasca-proses JPEG. */
    fun setStyle(i: Int) {
        styleIdx = ((i % styleNames.size) + styleNames.size) % styleNames.size
        save()
        if (fxProc != null) fxProc?.setStyle(styleMatrix(styleIdx)) else bind()
    }

    private suspend fun applyStyleToJpeg(uri: Uri) = withContext(Dispatchers.IO) {
        val arr = styleMatrix(styleIdx) ?: return@withContext
        try {
            val src = decodeBitmap(ctx, uri, 4096) ?: return@withContext
            val out = Bitmap.createBitmap(src.width, src.height, Bitmap.Config.ARGB_8888)
            val paint = Paint().apply { colorFilter = ColorMatrixColorFilter(ColorMatrix(arr)) }
            Canvas(out).drawBitmap(src, 0f, 0f, paint)
            ctx.contentResolver.openOutputStream(uri, "wt")?.use { out.compress(Bitmap.CompressFormat.JPEG, 95, it) }
            src.recycle(); out.recycle()
        } catch (_: Exception) {}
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
        if (recordingNow) { if (tlRunning) tlRunning = false else stopVideo(); return }
        if (directActive) { directPhoto(); return }
        if (mode == Mode.TIMELAPSE) { timelapse(); return }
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
        if (imageCapture == null && mode == Mode.PORTRAIT) portraitSnapshot() else photo()
    }

    private suspend fun directPhoto() {
        val dc = direct ?: return
        if (mode.isVideo) { message = "Video belum didukung di jalur ultrawide langsung; pakai mode PHOTO."; return }
        if (timer > 0) { for (i in timer downTo 1) { countdown = i; delay(1000) }; countdown = 0 }
        val uri = suspendCancellableCoroutine<Uri?> { c -> dc.capture { u -> handler.post { if (c.isActive) c.resume(u) } } }
        if (uri != null) lastUri = uri else message = "Gagal menyimpan foto ultrawide"
    }

    fun closeDirect() {
        if (!directActive) return
        direct?.close()
        directActive = false
    }

    /** Jalur D: buka Camera ID langsung lewat Camera2. Mengembalikan true bila preview berjalan. */
    suspend fun openDirect(id: String): Boolean {
        val p = provider ?: return false
        p.unbindAll()
        releaseFx()
        gyro.stop()
        swStabNow = false
        activeCamId = null
        physicalOverride = null
        directActive = true
        var waited = 0
        while (!directView.isAvailable && waited < 2500) { delay(50); waited += 50 }
        if (!directView.isAvailable) {
            directActive = false; bind()
            message = "TextureView ultrawide tidak siap."
            return false
        }
        val dc = direct ?: DirectCamera(ctx).also { direct = it }
        val res = suspendCancellableCoroutine<Pair<Boolean, String>> { c ->
            dc.open(id, directView, facing == CameraSelector.LENS_FACING_FRONT) { ok, msg ->
                handler.post { if (c.isActive) c.resume(ok to msg) }
            }
        }
        if (!res.first) {
            dc.close()
            directActive = false
            bind()
            message = "Jalur D (Camera2 langsung) ID $id ditolak: ${res.second}\nKamera terbaca:\n$lensDump"
            return false
        }
        dc.applyTransform(directView)
        zoom = 1f
        return true
    }

    /** Ringkasan pipeline GL + gyro untuk diagnostik di Setelan. */
    fun fxStats(): String {
        val pr = fxProc
        return if (pr == null) "GL: tidak aktif · ${gyro.debug()}"
        else "GL: aktif, frame=${pr.frames}, output=${pr.outCount} · ${gyro.debug()}"
    }

    private suspend fun awaitStreaming(timeoutMs: Long = 2500): Boolean {
        delay(300)
        var w = 300L
        while (w < timeoutMs) {
            if (previewView.previewStreamState.value == PreviewView.StreamState.STREAMING) return true
            delay(100); w += 100
        }
        return false
    }

    /** Time-lapse: foto otomatis tiap 2 detik sampai rana ditekan lagi (tersimpan sebagai IMG_TL_*). */
    private suspend fun timelapse() {
        if (imageCapture == null) { message = "Kamera foto belum siap"; return }
        tlRunning = true
        recordingNow = true
        val base = "IMG_TL_" + stamp()
        var n = 1
        while (tlRunning) {
            val uri = takeJpeg(base + "_" + String.format(Locale.US, "%04d", n))
            if (uri != null) { if (styleIdx != 0) applyStyleToJpeg(uri); lastUri = uri; n++ }
            var waited = 0
            while (tlRunning && waited < 2000) { delay(100); waited += 100 }
        }
        recordingNow = false
        message = "Time-lapse selesai: ${n - 1} foto tersimpan"
    }

    private fun stamp() = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())

    private fun torch(on: Boolean) {
        val f = camera?.cameraControl?.enableTorch(on) ?: return
        f.addListener({
            try { f.get(); torchError = null }
            catch (e: Exception) { torchError = (e.cause?.message ?: e.message ?: "gagal") }
        }, main)
    }

    /** Uji flash: nyalakan torch 1,5 detik dan laporkan hasilnya. */
    suspend fun testFlash() {
        val c = camera
        if (c == null) { message = "Kamera belum siap"; return }
        val unit = c.cameraInfo.hasFlashUnit()
        torchError = null
        torch(true)
        delay(1500)
        val st = c.cameraInfo.torchState.value
        torch(false)
        delay(300)
        message = "Uji flash: unit=${if (unit) "ada" else "TIDAK ada"}, torchState=$st" +
            (torchError?.let { ", error=$it" } ?: "")
    }

    private suspend fun blinkFlash() {
        val on = longArrayOf(450L, 280L, 120L)[flashSpeed.coerceIn(0, 2)]
        val off = longArrayOf(350L, 220L, 90L)[flashSpeed.coerceIn(0, 2)]
        if (facing == CameraSelector.LENS_FACING_BACK && hasFlash) {
            torchError = null
            repeat(3) { torch(true); delay(on); torch(false); delay(off) }
            torchError?.let { message = "Torch gagal menyala: $it" }
        } else {
            repeat(2) { screenFlash = true; delay(on); screenFlash = false; delay(off) }
        }
    }

    /** Foto Potret fallback: ambil satu frame hasil render OpenGL (bokeh ML Kit), simpan sebagai JPEG. */
    private suspend fun portraitSnapshot() {
        val proc = fxProc ?: run { message = "Bokeh belum siap, coba lagi."; return }
        val bmp = withTimeoutOrNull(2500) {
            suspendCancellableCoroutine<Bitmap?> { c -> proc.requestSnapshot { b -> if (c.isActive) c.resume(b) } }
        }
        if (bmp == null) { message = "Gagal mengambil foto bokeh"; return }
        val uri = withContext(Dispatchers.IO) { saveBitmap(bmp, "IMG_" + stamp()) }
        if (uri != null) lastUri = uri else message = "Gagal menyimpan foto"
    }

    private fun saveBitmap(bmp: Bitmap, name: String): Uri? {
        val cv = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, name)
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            if (Build.VERSION.SDK_INT >= 29) put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/uiCam")
        }
        val uri = ctx.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cv) ?: return null
        ctx.contentResolver.openOutputStream(uri)?.use { bmp.compress(Bitmap.CompressFormat.JPEG, 95, it) }
        return uri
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

        val isLive = live && videoCapture != null && !(flash != FlashMode.OFF && back && hasFlash)
        val name = (if (isLive) "LIVE_" else "IMG_") + stamp()
        var liveRec: Recording? = null
        if (isLive) {
            liveRec = startRec(name, audio = true)
            delay(700)
        }
        val uri = takeJpeg(name)
        if (uri != null && styleIdx != 0) applyStyleToJpeg(uri)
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
