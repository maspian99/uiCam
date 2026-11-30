package com.uicam.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.opengl.Matrix
import android.os.Handler
import android.os.HandlerThread
import android.view.Surface
import androidx.camera.core.CameraEffect
import androidx.camera.core.SurfaceOutput
import androidx.camera.core.SurfaceProcessor
import androidx.camera.core.SurfaceRequest
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.setValue
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.Executor
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

// =====================================================================================
//  1. SENSOR: Hybrid Gyro-EIS
// =====================================================================================

/**
 * Stabilisasi gyro fisika murni di sumbu perangkat (portrait):
 *  - TYPE_GYROSCOPE pada SENSOR_DELAY_FASTEST, kecepatan sudut diintegrasi jadi sudut tiap sumbu.
 *  - Pegas teredam kritis (low-pass) mengikuti sudut; guncangan = sudut - sudut terhaluskan.
 *  - Riwayat 512 sampel (timestamp, guncangan) disimpan supaya tiap frame kamera memakai guncangan
 *    PADA WAKTU FRAME ITU (sinkron timestamp), bukan nilai terbaru, seperti EIS sungguhan.
 * Sumbu: [0] = X (pitch), [1] = Y (yaw), [2] = Z (roll), semua dalam radian.
 */
class GyroStab(ctx: Context) : SensorEventListener {
    companion object {
        const val OVERSCAN = 1.12f
        private const val N = 512
    }

    private val sm = ctx.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val sensor: Sensor? = sm.getDefaultSensor(Sensor.TYPE_GYROSCOPE)

    @Volatile var invert = false
    @Volatile var invertProvider: () -> Boolean = { false }
    @Volatile var rateHz = 0

    val available get() = sensor != null

    private val tsBuf = LongArray(N)
    private val bx = FloatArray(N)
    private val by = FloatArray(N)
    private val bz = FloatArray(N)
    private var head = 0
    private var count = 0

    private val theta = FloatArray(3)
    private val smooth = FloatArray(3)
    private val vel = FloatArray(3)
    private var last = 0L
    private var running = false
    private var rateN = 0
    private var rateT0 = 0L

    // frekuensi alami pegas peredam (rad/s) ~ 2.9 Hz: getaran tangan diredam, gerakan sengaja lolos
    private val omega = 18f

    fun start() {
        if (running) return
        running = true
        last = 0L; rateN = 0; rateT0 = 0L
        theta.fill(0f); smooth.fill(0f); vel.fill(0f)
        synchronized(this) { head = 0; count = 0 }
        sensor?.let { sm.registerListener(this, it, SensorManager.SENSOR_DELAY_FASTEST) }
    }

    fun stop() {
        if (!running) return
        running = false
        sm.unregisterListener(this)
        rateHz = 0
    }

    override fun onSensorChanged(e: SensorEvent) {
        val dt = if (last == 0L) 0.005f else ((e.timestamp - last) / 1_000_000_000f).coerceIn(0.0005f, 0.05f)
        last = e.timestamp
        for (i in 0..2) {
            theta[i] += e.values[i] * dt
            val err = theta[i] - smooth[i]
            val acc = omega * omega * err - 2f * omega * vel[i]
            vel[i] += acc * dt
            smooth[i] += vel[i] * dt
        }
        synchronized(this) {
            tsBuf[head] = e.timestamp
            bx[head] = theta[0] - smooth[0]
            by[head] = theta[1] - smooth[1]
            bz[head] = theta[2] - smooth[2]
            head = (head + 1) % N
            if (count < N) count++
        }
        if (rateT0 == 0L) rateT0 = e.timestamp
        rateN++
        if (e.timestamp - rateT0 >= 1_000_000_000L) { rateHz = rateN; rateN = 0; rateT0 = e.timestamp }
    }

    override fun onAccuracyChanged(s: Sensor?, a: Int) {}

    /** Guncangan (rad) pada waktu tsNs; tsNs <= 0 atau di luar riwayat = sampel terbaru. */
    @Synchronized
    fun at(tsNs: Long, out: FloatArray) {
        if (count == 0) { out.fill(0f); return }
        val latest = (head - 1 + N) % N
        var idx = latest
        if (tsNs > 0L && tsNs <= tsBuf[latest] + 200_000_000L) {
            var steps = 0
            while (steps < count - 1 && tsBuf[idx] > tsNs) { idx = (idx - 1 + N) % N; steps++ }
        }
        out[0] = bx[idx]; out[1] = by[idx]; out[2] = bz[idx]
    }

    @Synchronized
    fun debug(): String {
        if (count == 0) return "gyro: belum ada data (${if (available) "sensor ada" else "TIDAK ada sensor"})"
        val l = (head - 1 + N) % N
        return String.format(
            java.util.Locale.US, "gyro %d Hz · guncangan X=%.2f° Y=%.2f° Z=%.2f°",
            rateHz, Math.toDegrees(bx[l].toDouble()), Math.toDegrees(by[l].toDouble()), Math.toDegrees(bz[l].toDouble())
        )
    }
}

// =====================================================================================
//  2. PIPELINE OPENGL: dynamic crop/translate/rotate + bokeh, sebelum Preview & Recorder
// =====================================================================================

/** CameraEffect yang menyambungkan [GyroSurfaceProcessor] ke Preview dan/atau VideoCapture. */
class GyroEffect(targets: Int, val proc: GyroSurfaceProcessor) :
    CameraEffect(targets, proc.executor, proc, androidx.core.util.Consumer<Throwable> { })

/**
 * SurfaceProcessor OpenGL ES 2.0.
 * - 1 input (SurfaceTexture OES dari kamera) -> N output (Preview dan/atau VideoCapture).
 * - Matriks stabilisasi (overscan 1.12 + translasi + rotasi dari [GyroStab]) dihitung PER FRAME
 *   dan dipakai untuk semua output, jadi hasil .mp4 ikut stabil.
 * - Bokeh software: mask segmentasi orang (ML Kit) + blur latar di fragment shader.
 * - Snapshot: satu frame hasil render preview dibaca (glReadPixels) untuk foto Potret fallback.
 *
 * @param rotationOverride -1 = otomatis (SurfaceOutput.getRotationDegrees bila ada), 0/90/180/270 = paksa.
 */
class GyroSurfaceProcessor(
    private val gyro: GyroStab,
    private val front: Boolean,
    @Volatile var stab: Boolean,
    @Volatile var bokeh: Boolean,
    private val rotationOverride: Int,
    private val focalEq: Float,
    private val tsRealtime: Boolean,
    private val zoomProvider: () -> Float
) : SurfaceProcessor {
    @Volatile var frames = 0L
    @Volatile var outCount = 0
    private val sh3 = FloatArray(3)

    private class Out(val surface: EGLSurface, val w: Int, val h: Int, val isPreview: Boolean, val rot: Int)

    private val thread = HandlerThread("uicam-gl").also { it.start() }
    private val handler = Handler(thread.looper)
    val executor: Executor = Executor { handler.post(it) }

    @Volatile private var released = false
    @Volatile private var maskBytes: ByteArray? = null
    @Volatile private var maskW = 0
    @Volatile private var maskH = 0
    @Volatile private var maskDirty = false
    @Volatile private var snapshotCb: ((Bitmap?) -> Unit)? = null
    @Volatile var blurRadius = 0.018f
    @Volatile private var colorMat: FloatArray? = null

    private var eglDisplay: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT
    private var eglConfig: EGLConfig? = null
    private var pbuffer: EGLSurface = EGL14.EGL_NO_SURFACE
    private var glReady = false

    private var program = 0
    private var aPos = 0
    private var aTex = 0
    private var uTexMat = 0
    private var uStab = 0
    private var uMaskMat = 0
    private var uSTex = 0
    private var uSMask = 0
    private var uBokeh = 0
    private var uFlipX = 0
    private var uRadius = 0
    private var uColorMat = 0
    private var uColorOff = 0
    private var oesTex = 0
    private var maskTex = 0
    private var maskReady = false

    private var surfaceTexture: SurfaceTexture? = null
    private val outputs = LinkedHashMap<SurfaceOutput, Out>()

    private val texM = FloatArray(16)
    private val fin = FloatArray(16)
    private val finalM = FloatArray(16)
    private val stabM = FloatArray(16)
    private val maskM = FloatArray(16)
    private val cm4 = FloatArray(16)
    private val co4 = FloatArray(4)

    private val vbuf: FloatBuffer = ByteBuffer.allocateDirect(8 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
        .apply { put(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)); position(0) }
    private val tbuf: FloatBuffer = ByteBuffer.allocateDirect(8 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
        .apply { put(floatArrayOf(0f, 0f, 1f, 0f, 0f, 1f, 1f, 1f)); position(0) }

    // ---------------- API publik ----------------

    /** Mask orang 0..255 (upright, sesuai orientasi layar). Aman dipanggil dari thread mana pun. */
    fun setMask(bytes: ByteArray, w: Int, h: Int) {
        maskBytes = bytes; maskW = w; maskH = h; maskDirty = true
    }

    /** Minta satu frame hasil render preview (bokeh + stabilisasi) sebagai Bitmap upright. */
    /** Matriks warna 4x5 (ColorMatrix, offset 0..255) atau null untuk standar. */
    fun setStyle(arr: FloatArray?) { colorMat = arr?.copyOf() }

    fun requestSnapshot(cb: (Bitmap?) -> Unit) { snapshotCb = cb }

    fun release() {
        handler.post {
            if (released) return@post
            released = true
            try {
                outputs.values.forEach { EGL14.eglDestroySurface(eglDisplay, it.surface) }
                outputs.clear()
                if (glReady) {
                    GLES20.glDeleteProgram(program)
                    EGL14.eglMakeCurrent(eglDisplay, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
                    EGL14.eglDestroySurface(eglDisplay, pbuffer)
                    EGL14.eglDestroyContext(eglDisplay, eglContext)
                    EGL14.eglTerminate(eglDisplay)
                }
            } catch (_: Throwable) {}
            thread.quitSafely()
        }
    }

    // ---------------- SurfaceProcessor ----------------

    override fun onInputSurface(request: SurfaceRequest) {
        handler.post {
            if (released) { request.willNotProvideSurface(); return@post }
            if (!ensureGl()) { request.willNotProvideSurface(); return@post }
            val ids = IntArray(1)
            GLES20.glGenTextures(1, ids, 0)
            val tex = ids[0]
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, tex)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
            oesTex = tex
            val st = SurfaceTexture(tex)
            st.setDefaultBufferSize(request.resolution.width, request.resolution.height)
            val surface = Surface(st)
            surfaceTexture = st
            st.setOnFrameAvailableListener({ drawFrame() }, handler)
            request.provideSurface(surface, executor) {
                st.setOnFrameAvailableListener(null)
                surface.release()
                st.release()
                if (surfaceTexture === st) surfaceTexture = null
                try { GLES20.glDeleteTextures(1, intArrayOf(tex), 0) } catch (_: Throwable) {}
            }
        }
    }

    override fun onOutputSurface(output: SurfaceOutput) {
        handler.post {
            if (released || !ensureGl()) { output.close(); return@post }
            val surface = output.getSurface(executor) {
                val o = outputs.remove(output)
                if (o != null) try { EGL14.eglDestroySurface(eglDisplay, o.surface) } catch (_: Throwable) {}
                outCount = outputs.size
                output.close()
            }
            val es = EGL14.eglCreateWindowSurface(eglDisplay, eglConfig, surface, intArrayOf(EGL14.EGL_NONE), 0)
            val isPreview = (output.targets and CameraEffect.PREVIEW) != 0
            val rot = if (rotationOverride >= 0) rotationOverride else rotationOf(output)
            outputs[output] = Out(es, output.size.width, output.size.height, isPreview, rot)
            outCount = outputs.size
        }
    }

    /** SurfaceOutput.getRotationDegrees (jika versi CameraX menyediakan), lewat refleksi. */
    private fun rotationOf(o: SurfaceOutput): Int = try {
        ((o.javaClass.getMethod("getRotationDegrees").invoke(o) as Int) % 360 + 360) % 360
    } catch (_: Throwable) { 0 }

    // ---------------- EGL / GL ----------------

    private fun ensureGl(): Boolean {
        if (glReady) return true
        return try {
            eglDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
            val v = IntArray(2)
            EGL14.eglInitialize(eglDisplay, v, 0, v, 1)
            val attribs = intArrayOf(
                EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8,
                EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                EGLExt.EGL_RECORDABLE_ANDROID, 1, EGL14.EGL_NONE
            )
            val configs = arrayOfNulls<EGLConfig>(1)
            val num = IntArray(1)
            EGL14.eglChooseConfig(eglDisplay, attribs, 0, configs, 0, 1, num, 0)
            eglConfig = configs[0]
            eglContext = EGL14.eglCreateContext(
                eglDisplay, eglConfig, EGL14.EGL_NO_CONTEXT,
                intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0
            )
            pbuffer = EGL14.eglCreatePbufferSurface(
                eglDisplay, eglConfig, intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE), 0
            )
            EGL14.eglMakeCurrent(eglDisplay, pbuffer, pbuffer, eglContext)

            program = buildProgram(VERT, FRAG)
            aPos = GLES20.glGetAttribLocation(program, "aPosition")
            aTex = GLES20.glGetAttribLocation(program, "aTexCoord")
            uTexMat = GLES20.glGetUniformLocation(program, "uTexMatrix")
            uStab = GLES20.glGetUniformLocation(program, "uStab")
            uMaskMat = GLES20.glGetUniformLocation(program, "uMaskMat")
            uSTex = GLES20.glGetUniformLocation(program, "sTex")
            uSMask = GLES20.glGetUniformLocation(program, "sMask")
            uBokeh = GLES20.glGetUniformLocation(program, "uBokeh")
            uFlipX = GLES20.glGetUniformLocation(program, "uFlipX")
            uRadius = GLES20.glGetUniformLocation(program, "uRadius")
            uColorMat = GLES20.glGetUniformLocation(program, "uColorMat")
            uColorOff = GLES20.glGetUniformLocation(program, "uColorOff")

            val ids = IntArray(1)
            GLES20.glGenTextures(1, ids, 0)
            maskTex = ids[0]
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, maskTex)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
            glReady = true
            true
        } catch (e: Throwable) { false }
    }

    private fun buildProgram(vs: String, fs: String): Int {
        fun sh(type: Int, src: String): Int {
            val s = GLES20.glCreateShader(type)
            GLES20.glShaderSource(s, src)
            GLES20.glCompileShader(s)
            val ok = IntArray(1)
            GLES20.glGetShaderiv(s, GLES20.GL_COMPILE_STATUS, ok, 0)
            if (ok[0] == 0) throw RuntimeException("shader: " + GLES20.glGetShaderInfoLog(s))
            return s
        }
        val p = GLES20.glCreateProgram()
        GLES20.glAttachShader(p, sh(GLES20.GL_VERTEX_SHADER, vs))
        GLES20.glAttachShader(p, sh(GLES20.GL_FRAGMENT_SHADER, fs))
        GLES20.glLinkProgram(p)
        val ok = IntArray(1)
        GLES20.glGetProgramiv(p, GLES20.GL_LINK_STATUS, ok, 0)
        if (ok[0] == 0) throw RuntimeException("link: " + GLES20.glGetProgramInfoLog(p))
        return p
    }

    private fun uploadMaskIfNeeded() {
        if (!maskDirty) return
        val b = maskBytes ?: return
        val w = maskW; val h = maskH
        if (w <= 0 || h <= 0 || b.size < w * h) return
        maskDirty = false
        GLES20.glActiveTexture(GLES20.GL_TEXTURE1)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, maskTex)
        GLES20.glPixelStorei(GLES20.GL_UNPACK_ALIGNMENT, 1)
        GLES20.glTexImage2D(
            GLES20.GL_TEXTURE_2D, 0, GLES20.GL_LUMINANCE, w, h, 0,
            GLES20.GL_LUMINANCE, GLES20.GL_UNSIGNED_BYTE, ByteBuffer.wrap(b, 0, w * h)
        )
        maskReady = true
    }

    /**
     * Matriks stabilisasi di ruang UV output (kolom-mayor, 4x4).
     * Fisika EIS: pergeseran piksel = -f * sudut guncangan, f = (fokus ekuivalen / 24mm) * lebar * zoom.
     *  - back : yaw(Y) > 0 = kamera menoleh kiri -> gambar bergeser kanan -> kompensasi ke kiri
     *           pitch(X) > 0 = kamera menengadah -> gambar turun -> kompensasi ke atas
     *           roll(Z) > 0 = HP berputar CCW -> gambar berputar CW -> kompensasi CCW
     *  - depan: ketiga arah dibalik (kamera menghadap pengguna, tampilan cermin).
     * Guncangan diambil pada waktu frame (timestamp) dari riwayat gyro.
     */
    private fun buildStab(w: Int, h: Int, rot: Int, ts: Long) {
        Matrix.setIdentityM(stabM, 0)
        if (!stab || !gyro.available) return
        gyro.at(if (tsRealtime) ts else -1L, sh3)
        val sg = if (gyro.invert != gyro.invertProvider()) -1f else 1f
        val fr = if (front) -1f else 1f
        val swap = rot == 90 || rot == 270
        val sw = (if (swap) h else w).toFloat()
        val shh = (if (swap) w else h).toFloat()
        val fpx = (focalEq / 24f) * zoomProvider().coerceAtLeast(0.5f) * sw
        val lim = (GyroStab.OVERSCAN - 1f) / 2f - 0.01f
        val sx = (-fpx * sh3[1] * sg * fr).coerceIn(-lim * sw, lim * sw)      // + = kanan
        val sy = (-fpx * sh3[0] * sg * fr).coerceIn(-lim * shh, lim * shh)    // + = bawah
        val rollCw = (-Math.toDegrees(sh3[2].toDouble()).toFloat() * sg * fr).coerceIn(-4f, 4f)
        val r = Math.toRadians(rot.toDouble())
        val c = cos(r).toFloat(); val s = sin(r).toFloat()
        val ox = c * sx + s * sy              // putar vektor ke ruang buffer output
        val oy = -s * sx + c * sy
        val tx = -ox / w                      // sampling bergeser berlawanan arah konten
        val ty = oy / h
        val roll = if (swap || rot == 180) -rollCw else rollCw
        Matrix.translateM(stabM, 0, 0.5f + tx, 0.5f + ty, 0f)
        Matrix.scaleM(stabM, 0, 1f / GyroStab.OVERSCAN, 1f / GyroStab.OVERSCAN, 1f)
        Matrix.scaleM(stabM, 0, 1f / w, 1f / h, 1f)
        Matrix.rotateM(stabM, 0, roll, 0f, 0f, 1f)
        Matrix.scaleM(stabM, 0, w.toFloat(), h.toFloat(), 1f)
        Matrix.translateM(stabM, 0, -0.5f, -0.5f, 0f)
    }

    /** UV output -> UV mask upright: putar balik sebesar rotasi output. */
    private fun buildMaskMat(rot: Int) {
        Matrix.setIdentityM(maskM, 0)
        if (rot == 0) return
        Matrix.translateM(maskM, 0, 0.5f, 0.5f, 0f)
        Matrix.rotateM(maskM, 0, -rot.toFloat(), 0f, 0f, 1f)
        Matrix.translateM(maskM, 0, -0.5f, -0.5f, 0f)
    }

    private fun drawFrame() {
        val st = surfaceTexture ?: return
        if (released || !glReady) return
        try { st.updateTexImage() } catch (_: Throwable) { return }
        st.getTransformMatrix(texM)
        val ts = st.timestamp
        frames++
        for ((out, info) in outputs) {
            EGL14.eglMakeCurrent(eglDisplay, info.surface, info.surface, eglContext)
            uploadMaskIfNeeded()
            GLES20.glViewport(0, 0, info.w, info.h)
            out.updateTransformMatrix(fin, texM)
            buildStab(info.w, info.h, info.rot, ts)
            buildMaskMat(info.rot)
            Matrix.multiplyMM(finalM, 0, fin, 0, stabM, 0)
            draw()
            if (info.isPreview) snapshotCb?.let { cb ->
                snapshotCb = null
                cb(readSnapshot(info.w, info.h, info.rot))
            }
            EGLExt.eglPresentationTimeANDROID(eglDisplay, info.surface, ts)
            EGL14.eglSwapBuffers(eglDisplay, info.surface)
        }
    }

    private fun draw() {
        GLES20.glUseProgram(program)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTex)
        GLES20.glUniform1i(uSTex, 0)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE1)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, maskTex)
        GLES20.glUniform1i(uSMask, 1)
        GLES20.glUniformMatrix4fv(uTexMat, 1, false, finalM, 0)
        GLES20.glUniformMatrix4fv(uStab, 1, false, stabM, 0)
        GLES20.glUniformMatrix4fv(uMaskMat, 1, false, maskM, 0)
        GLES20.glUniform1f(uBokeh, if (bokeh && maskReady) 1f else 0f)
        GLES20.glUniform1f(uFlipX, if (front) 1f else 0f)
        GLES20.glUniform1f(uRadius, blurRadius)
        val a = colorMat
        if (a == null) {
            Matrix.setIdentityM(cm4, 0)
            co4.fill(0f)
        } else {
            for (c in 0..3) for (r in 0..3) cm4[c * 4 + r] = a[r * 5 + c]
            co4[0] = a[4] / 255f; co4[1] = a[9] / 255f; co4[2] = a[14] / 255f; co4[3] = 0f
        }
        GLES20.glUniformMatrix4fv(uColorMat, 1, false, cm4, 0)
        GLES20.glUniform4fv(uColorOff, 1, co4, 0)
        GLES20.glEnableVertexAttribArray(aPos)
        GLES20.glVertexAttribPointer(aPos, 2, GLES20.GL_FLOAT, false, 0, vbuf)
        GLES20.glEnableVertexAttribArray(aTex)
        GLES20.glVertexAttribPointer(aTex, 2, GLES20.GL_FLOAT, false, 0, tbuf)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        GLES20.glDisableVertexAttribArray(aPos)
        GLES20.glDisableVertexAttribArray(aTex)
    }

    private fun readSnapshot(w: Int, h: Int, rot: Int): Bitmap? = try {
        val buf = ByteBuffer.allocateDirect(w * h * 4).order(ByteOrder.nativeOrder())
        GLES20.glReadPixels(0, 0, w, h, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, buf)
        buf.rewind()
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        bmp.copyPixelsFromBuffer(buf)
        val m = android.graphics.Matrix()
        m.preScale(1f, -1f)                    // GL berorientasi bawah-ke-atas
        m.postRotate(rot.toFloat())            // jadikan upright
        Bitmap.createBitmap(bmp, 0, 0, w, h, m, false)
    } catch (_: Throwable) { null }

    private companion object {
        const val VERT = """
            uniform mat4 uTexMatrix;
            uniform mat4 uStab;
            attribute vec4 aPosition;
            attribute vec4 aTexCoord;
            varying vec2 vTex;
            varying vec2 vStab;
            void main() {
                gl_Position = aPosition;
                vTex = (uTexMatrix * aTexCoord).xy;
                vStab = (uStab * aTexCoord).xy;
            }
        """
        const val FRAG = """
            #extension GL_OES_EGL_image_external : require
            precision mediump float;
            varying vec2 vTex;
            varying vec2 vStab;
            uniform samplerExternalOES sTex;
            uniform sampler2D sMask;
            uniform mat4 uMaskMat;
            uniform mat4 uColorMat;
            uniform vec4 uColorOff;
            uniform float uBokeh;
            uniform float uFlipX;
            uniform float uRadius;
            void main() {
                vec4 sharp = texture2D(sTex, vTex);
                vec3 col = sharp.rgb;
                if (uBokeh > 0.5) {
                    vec2 mc = (uMaskMat * vec4(vStab, 0.0, 1.0)).xy;
                    float mx = mix(mc.x, 1.0 - mc.x, uFlipX);
                    float m = texture2D(sMask, vec2(mx, 1.0 - mc.y)).r;
                    vec3 acc = vec3(0.0);
                    for (int i = 0; i < 14; i++) {
                        float fi = float(i);
                        float a = fi * 2.39996;
                        float r = sqrt((fi + 0.5) / 14.0) * uRadius;
                        acc += texture2D(sTex, vTex + vec2(cos(a), sin(a)) * r).rgb;
                    }
                    vec3 blur = acc / 14.0;
                    col = mix(blur, sharp.rgb, smoothstep(0.3, 0.7, m));
                }
                vec3 outc = (uColorMat * vec4(col, 1.0)).rgb + uColorOff.rgb;
                gl_FragColor = vec4(clamp(outc, 0.0, 1.0), 1.0);
            }
        """
    }
}
