package com.uicam.app

import android.graphics.Bitmap
import android.net.Uri
import android.widget.Toast
import androidx.camera.core.CameraSelector
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.inset
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

private val Yellow = Color(0xFFFFD60A)
private val Red = Color(0xFFFF3B30)

/** Pegas UI tunggal untuk semua interaksi. */
private fun <T> ui() = spring<T>(dampingRatio = 0.72f, stiffness = 380f)

// ================= REALISTIC LIQUID GLASS =================

/**
 * Kaca optik berlapis:
 *  1. tint gelap 0xFF1C1C1E alfa 0.45 + gradasi inner glow (terang di atas, bayangan dalam di bawah)
 *  2. pita kilau halus yang bergeser mengikuti kemiringan HP (GlassTilt, hanya fase draw)
 *  3. rim spesifik 1.2.dp: putih 0.75 kiri-atas -> transparan di tengah -> 0.35 kanan-bawah,
 *     ARAH GRADASINYA bergeser mengikuti sensor sehingga kaca tampak memantulkan cahaya
 *  4. garis tepi dalam (kesan ketebalan kaca) + bayangan luar lembut agar kapsul tampak melayang
 * Catatan: backdrop blur sungguhan di atas preview kamera tidak dipakai (membunuh FPS); kedalaman
 * kaca dibuat dari lapisan di atas.
 */
fun Modifier.realisticGlass(
    shape: Shape = RoundedCornerShape(24.dp),
    tint: Color = Color(0xFF1C1C1E).copy(alpha = 0.45f)
): Modifier =
    this.shadow(12.dp, shape, clip = false, ambientColor = Color(0x40000000), spotColor = Color(0x55000000))
        .clip(shape)
        .background(tint)
        .background(
            Brush.verticalGradient(
                listOf(Color.White.copy(0.18f), Color.White.copy(0.03f), Color.Transparent, Color.Black.copy(0.14f))
            )
        )
        .drawBehind {
            val cx = size.width * (0.5f + GlassTilt.x * 0.8f)
            val w = size.width * 0.5f
            drawRect(
                Brush.linearGradient(
                    colors = listOf(Color.Transparent, Color.White.copy(0.12f), Color.Transparent),
                    start = Offset(cx - w, 0f), end = Offset(cx + w, size.height)
                )
            )
        }
        .drawWithContent {
            drawContent()
            val tx = GlassTilt.x * 0.35f
            val ty = GlassTilt.y * 0.2f
            val rim = Brush.linearGradient(
                0f to Color.White.copy(0.75f), 0.5f to Color.White.copy(0.04f), 1f to Color.White.copy(0.35f),
                start = Offset(size.width * tx, size.height * ty),
                end = Offset(size.width * (1f + tx), size.height * (1f + ty))
            )
            drawPath(outlinePath(shape.createOutline(size, layoutDirection, this)), rim, style = Stroke(1.2.dp.toPx()))
            inset(2.dp.toPx()) {
                drawPath(outlinePath(shape.createOutline(this.size, layoutDirection, this)), Color.White.copy(0.07f), style = Stroke(1.dp.toPx()))
            }
        }

/** Outline bentuk -> Path (dipakai untuk menggambar rim kaca dengan gradasi dinamis). */
private fun outlinePath(o: Outline): Path = when (o) {
    is Outline.Rectangle -> Path().apply { addRect(o.rect) }
    is Outline.Rounded -> Path().apply { addRoundRect(o.roundRect) }
    is Outline.Generic -> o.path
}

/** Nama lama dipertahankan agar seluruh layar tetap konsisten. */
fun Modifier.liquidGlass(
    shape: Shape = RoundedCornerShape(24.dp),
    base: Color = Color(0xFF1C1C1E).copy(alpha = 0.45f)
): Modifier = realisticGlass(shape, base)

@Composable
fun RealisticLiquidGlass(
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(24.dp),
    glow: Boolean = false,
    content: @Composable BoxScope.() -> Unit
) {
    Box(modifier.realisticGlass(shape)) {
        if (glow) Box(
            Modifier.align(Alignment.TopStart).offset(x = (-24).dp, y = (-24).dp).size(120.dp)
                .blur(26.dp).background(Color.White.copy(0.14f), CircleShape)
        )
        content()
    }
}

/** Tombol kaca bulat: ketuk + tekan lama, dengan pantulan membal saat ditekan. */
@Composable
private fun GlassCircle(
    size: Dp, onClick: () -> Unit, onLongClick: (() -> Unit)? = null, content: @Composable () -> Unit
) {
    var pressed by remember { mutableStateOf(false) }
    val sc by animateFloatAsState(if (pressed) 0.9f else 1f, ui(), label = "glassPress")
    Box(
        Modifier.size(size).graphicsLayer { scaleX = sc; scaleY = sc }.realisticGlass(CircleShape)
            .pointerInput(Unit) {
                detectTapGestures(
                    onPress = { pressed = true; tryAwaitRelease(); pressed = false },
                    onTap = { onClick() },
                    onLongPress = { onLongClick?.invoke() }
                )
            },
        contentAlignment = Alignment.Center
    ) { content() }
}

// ================= IKON =================

enum class Ic { BOLT, LIVE, TIMER, EXPOSURE, ASPECT, MENU6, FLIP, SUN, STAB, APERTURE, STYLES }

@Composable
fun Icon24(kind: Ic, color: Color = Color.White, size: Dp = 22.dp) {
    Canvas(Modifier.size(size)) {
        val s = this.size.width / 24f
        val sw = 1.7f * s
        val st = Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Round)
        fun p(x: Float, y: Float) = Offset(x * s, y * s)
        fun line(x1: Float, y1: Float, x2: Float, y2: Float) =
            drawLine(color, p(x1, y1), p(x2, y2), strokeWidth = sw, cap = StrokeCap.Round)
        fun poly(closed: Boolean, vararg v: Float): Path = Path().apply {
            moveTo(v[0] * s, v[1] * s)
            var i = 2
            while (i < v.size) { lineTo(v[i] * s, v[i + 1] * s); i += 2 }
            if (closed) close()
        }
        when (kind) {
            Ic.BOLT -> drawPath(poly(true, 13f, 3f, 6f, 13.5f, 11f, 13.5f, 10f, 21f, 18f, 10f, 13f, 10f), color, style = st)
            Ic.LIVE -> {
                drawCircle(color, 2.2f * s, p(12f, 12f), style = st)
                drawCircle(color, 6f * s, p(12f, 12f), style = st)
                drawCircle(
                    color, 9.5f * s, p(12f, 12f),
                    style = Stroke(sw, cap = StrokeCap.Round, pathEffect = PathEffect.dashPathEffect(floatArrayOf(1.2f * s, 3.2f * s)))
                )
            }
            Ic.TIMER -> {
                drawCircle(color, 8f * s, p(12f, 13f), style = st)
                line(12f, 13f, 12f, 8.5f); line(9.5f, 2.5f, 14.5f, 2.5f)
            }
            Ic.EXPOSURE -> {
                drawRoundRect(color, p(3.5f, 3.5f), Size(17f * s, 17f * s), CornerRadius(4f * s), style = st)
                line(12f, 5f, 12f, 11f); line(9f, 8f, 15f, 8f); line(9f, 17f, 15f, 17f)
            }
            Ic.ASPECT -> {
                drawRoundRect(color, p(3.5f, 6f), Size(17f * s, 12f * s), CornerRadius(2.5f * s), style = st)
                line(7f, 10f, 7f, 8.5f); line(7f, 8.5f, 8.5f, 8.5f)
                line(17f, 14f, 17f, 15.5f); line(17f, 15.5f, 15.5f, 15.5f)
            }
            Ic.MENU6 -> {
                for (x in listOf(8.5f, 15.5f)) for (y in listOf(6.5f, 12f, 17.5f)) drawCircle(color, 1.7f * s, p(x, y))
            }
            Ic.FLIP -> {
                drawArc(color, 200f, 130f, false, p(4f, 4f), Size(16f * s, 16f * s), style = st)
                drawArc(color, 20f, 130f, false, p(4f, 4f), Size(16f * s, 16f * s), style = st)
                drawPath(poly(false, 20f, 4f, 20f, 8f, 16f, 8f), color, style = st)
                drawPath(poly(false, 4f, 20f, 4f, 16f, 8f, 16f), color, style = st)
            }
            Ic.SUN -> {
                drawCircle(color, 3.5f * s, p(12f, 12f), style = st)
                line(12f, 2f, 12f, 5f); line(12f, 19f, 12f, 22f); line(2f, 12f, 5f, 12f); line(19f, 12f, 22f, 12f)
                line(5f, 5f, 7f, 7f); line(17f, 17f, 19f, 19f); line(19f, 5f, 17f, 7f); line(7f, 17f, 5f, 19f)
            }
            Ic.STAB -> {
                drawRoundRect(color, p(3.5f, 5.5f), Size(17f * s, 13f * s), CornerRadius(3f * s), style = st)
                line(8f, 10.5f, 16f, 10.5f); line(9.5f, 14f, 14.5f, 14f)
            }
            Ic.APERTURE -> {
                drawCircle(color, 9f * s, p(12f, 12f), style = st)
                val hex = FloatArray(12)
                for (k in 0 until 6) {
                    val a = Math.toRadians(k * 60.0 + 30.0)
                    hex[k * 2] = (12.0 + 4.5 * cos(a)).toFloat()
                    hex[k * 2 + 1] = (12.0 + 4.5 * sin(a)).toFloat()
                }
                drawPath(poly(true, *hex), color, style = st)
                for (k in 0 until 6 step 2) {
                    val a = Math.toRadians(k * 60.0 + 30.0)
                    line(hex[k * 2], hex[k * 2 + 1], (12.0 + 9.0 * cos(a)).toFloat(), (12.0 + 9.0 * sin(a)).toFloat())
                }
            }
            Ic.STYLES -> {
                drawCircle(color, 5f * s, p(12f, 8.5f), style = st)
                drawCircle(color, 5f * s, p(8.3f, 14.8f), style = st)
                drawCircle(color, 5f * s, p(15.7f, 14.8f), style = st)
            }
        }
    }
}

private fun flashLabel(f: FlashMode) = when (f) { FlashMode.OFF -> "OFF"; FlashMode.AUTO -> "AUTO"; FlashMode.ON -> "ON" }
private fun nextFlash(f: FlashMode) = FlashMode.values()[(f.ordinal + 1) % 3]
private fun formatLabel(engine: CameraEngine) = listOf("HD", "FHD", "4K")[engine.videoQuality.coerceIn(0, 2)] + " " + engine.effectiveFps

// ================= LAYAR UTAMA =================

@Composable
fun CameraScreen(engine: CameraEngine, @Suppress("UNUSED_PARAMETER") gyro: GyroStab) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val haptic = LocalHapticFeedback.current
    val level = remember { LevelSensor(ctx) }
    var showSettings by remember { mutableStateOf(false) }
    var showGallery by remember { mutableStateOf(false) }
    var menuOpen by remember { mutableStateOf(false) }
    var showExp by remember { mutableStateOf(false) }
    var modesExpanded by remember { mutableStateOf(false) }
    var modeTouch by remember { mutableIntStateOf(0) }
    var focusPt by remember { mutableStateOf<Offset?>(null) }
    var focusKey by remember { mutableIntStateOf(0) }
    var sweep by remember { mutableStateOf(0f) }
    val tick = { haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove) }
    val lensFade = animateFloatAsState(if (engine.lensSwitching) 1f else 0f, tween(120), label = "lensFade")

    DisposableEffect(Unit) { level.start(); onDispose { level.stop() } }
    LaunchedEffect(focusPt, focusKey) { if (focusPt != null) { delay(2400); focusPt = null } }
    LaunchedEffect(modesExpanded, modeTouch) { if (modesExpanded) { delay(3000); modesExpanded = false } }
    LaunchedEffect(engine.message) {
        engine.message?.let { Toast.makeText(ctx, it, Toast.LENGTH_LONG).show(); engine.message = null }
    }
    LaunchedEffect(engine.bindCount, engine.stabLevel) {
        if (engine.stabLevel != StabLevel.OFF) {
            delay(2500)
            if (!engine.stabActive && !engine.gyroOn) Toast.makeText(ctx, "Stabilizer belum terpasang. " + engine.stabHint(), Toast.LENGTH_LONG).show()
        }
    }
    val isLevel by remember { derivedStateOf { engine.levelOn && abs(level.roll) < 1f && abs(GlassTilt.y) < 0.85f } }
    LaunchedEffect(isLevel) { if (isLevel) tick() }

    Box(Modifier.fillMaxSize().background(Color.Black)) {

        // ===== viewfinder full-bleed (sudut 36.dp); rasio lain = bingkai di tengah =====
        val full = engine.ratio == Ratio.FULL
        val pvMod = if (full) Modifier.fillMaxSize()
        else Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(top = 56.dp)
            .fillMaxWidth().aspectRatio(engine.ratio.w.toFloat() / engine.ratio.h.toFloat())
        Box(pvMod.clip(RoundedCornerShape(if (full) 36.dp else 24.dp)).background(Color(0xFF111111))) {
            // stabilisasi gyro & bokeh dilakukan di pipeline OpenGL engine (preview + rekaman); tidak ada transform di UI
            AndroidView(
                factory = { engine.previewView },
                modifier = Modifier.fillMaxSize().graphicsLayer {
                    if (engine.facing == CameraSelector.LENS_FACING_FRONT && !engine.mirrorFront) scaleX = -1f
                }
            )
            if (engine.directActive) AndroidView(factory = { engine.directView }, modifier = Modifier.fillMaxSize())
            Box(Modifier.fillMaxSize().graphicsLayer { alpha = lensFade.value * 0.85f }.background(Color.Black))
            if (engine.grid) GridOverlay()
            if (engine.levelOn) LevelOverlay({ level.roll }, isLevel)
            Box(
                Modifier.fillMaxSize()
                    .pointerInput(Unit) { detectTapGestures { o -> focusPt = o; focusKey++; menuOpen = false; engine.focus(o.x, o.y) } }
                    .pointerInput(Unit) { detectTransformGestures { _, _, z, _ -> if (z != 1f) engine.pinch(z) } }
            )
            focusPt?.let { p ->
                Box(
                    Modifier.offset { IntOffset((p.x - 38.dp.toPx()).roundToInt(), (p.y - 38.dp.toPx()).roundToInt()) }
                        .size(76.dp).border(1.5.dp, Yellow, RoundedCornerShape(4.dp))
                )
                FocusExposureSlider(engine, p) { focusKey++ }
            }
            if (engine.countdown > 0)
                Text("${engine.countdown}", color = Color.White, fontSize = 96.sp,
                    fontWeight = FontWeight.Light, modifier = Modifier.align(Alignment.Center))
        }

        // scrim agar kontrol terbaca
        Box(Modifier.align(Alignment.TopCenter).fillMaxWidth().height(140.dp)
            .background(Brush.verticalGradient(listOf(Color(0x66000000), Color.Transparent))))
        Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(380.dp)
            .background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xC7080614)))))

        // ===== top bar: kiri = lencana kualitas/FPS, kanan = Stabilizer + Flash + Menu 6-titik =====
        Row(
            Modifier.align(Alignment.TopCenter).fillMaxWidth().statusBarsPadding().padding(horizontal = 20.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(Modifier.weight(1f).height(44.dp), verticalAlignment = Alignment.CenterVertically) {
                val badgeAlpha by animateFloatAsState(if (engine.mode.isVideo) 1f else 0f, ui(), label = "badge")
                Text(
                    formatLabel(engine), color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.graphicsLayer { alpha = badgeAlpha }
                        .clip(RoundedCornerShape(12.dp))
                        .clickable(enabled = engine.mode.isVideo) { tick(); engine.cycleVideoFormat() }
                        .padding(horizontal = 6.dp, vertical = 8.dp)
                )
                if (engine.recordingNow)
                    Text("● REC", color = Red, fontWeight = FontWeight.Bold, fontSize = 13.sp,
                        modifier = Modifier.padding(start = 10.dp))
            }
            val lit = engine.stabOn && (engine.stabActive || engine.gyroOn)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                // Stabilizer Gyro: ketuk = ON/OFF (GYRO+), tahan = putar OFF/EIS/GYRO+
                GlassCircle(40.dp, onClick = {
                    tick()
                    engine.stabLevel = if (engine.stabOn) StabLevel.OFF else StabLevel.GYRO
                    engine.bind()
                }, onLongClick = { tick(); engine.cycleStab() }) {
                    Icon24(Ic.STAB, if (lit) Yellow else if (engine.stabOn) Yellow.copy(0.55f) else Color.White.copy(0.9f), 20.dp)
                }
                GlassCircle(40.dp, onClick = { tick(); engine.flash = nextFlash(engine.flash) }) {
                    Icon24(Ic.BOLT, if (engine.flash != FlashMode.OFF) Yellow else Color.White, 20.dp)
                }
                GlassCircle(40.dp, onClick = { tick(); menuOpen = !menuOpen }) {
                    Icon24(Ic.MENU6, if (menuOpen) Yellow else Color.White, 20.dp)
                }
            }
        }

        // ===== bottom control deck (usap ke atas untuk membuka menu) =====
        Column(
            Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 10.dp)
                .pointerInput(Unit) {
                    detectVerticalDragGestures(onDragStart = { sweep = 0f }, onDragEnd = { sweep = 0f }) { _, dy ->
                        sweep += dy
                        if (sweep < -48.dp.toPx()) { if (!menuOpen) tick(); menuOpen = true; sweep = 0f }
                        else if (sweep > 48.dp.toPx()) { menuOpen = false; sweep = 0f }
                    }
                },
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            // --- Pop-Out Control Menu (kartu Liquid Glass besar) ---
            AnimatedVisibility(
                visible = menuOpen,
                enter = fadeIn(ui()) + scaleIn(ui(), initialScale = 0.9f, transformOrigin = TransformOrigin(0.5f, 1f)),
                exit = fadeOut(ui()) + scaleOut(ui(), targetScale = 0.92f, transformOrigin = TransformOrigin(0.5f, 1f))
            ) {
                Column {
                    RealisticLiquidGlass(Modifier.padding(horizontal = 16.dp).fillMaxWidth(), RoundedCornerShape(34.dp), glow = true) {
                        Column(
                            Modifier.padding(horizontal = 14.dp, vertical = 18.dp),
                            verticalArrangement = Arrangement.spacedBy(16.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                                MenuBtn(Ic.BOLT, "FLASH", flashLabel(engine.flash), engine.flash != FlashMode.OFF) {
                                    engine.flash = nextFlash(engine.flash)
                                }
                                MenuBtn(
                                    Ic.APERTURE, "APERTURE",
                                    if (engine.bokehSource == "ML Kit") CameraEngine.apertureNames[engine.bokehLevel]
                                    else if (engine.bokehSource == "bawaan HP") "HP" else "-",
                                    engine.bokehSource != "-"
                                ) { engine.cycleBokeh() }
                                MenuBtn(Ic.TIMER, "TIMER", if (engine.timer == 0) "OFF" else "${engine.timer}S", engine.timer != 0) {
                                    engine.timer = when (engine.timer) { 0 -> 3; 3 -> 10; else -> 0 }; engine.save()
                                }
                            }
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                                MenuBtn(Ic.EXPOSURE, "EXPOSURE", engine.expLabel(), engine.exposureIndex != 0 || showExp) {
                                    showExp = !showExp
                                }
                                MenuBtn(Ic.STYLES, "STYLES", CameraEngine.styleNames[engine.styleIdx], engine.styleIdx != 0) {
                                    engine.setStyle(engine.styleIdx + 1)
                                }
                                MenuBtn(Ic.ASPECT, "ASPECT", engine.ratio.label, engine.ratio != Ratio.FULL) {
                                    engine.ratio = Ratio.values()[(engine.ratio.ordinal + 1) % Ratio.values().size]; engine.bind()
                                }
                            }
                            AnimatedVisibility(visible = showExp, enter = fadeIn(ui()) + scaleIn(ui(), initialScale = 0.95f), exit = fadeOut(ui())) {
                                ExposureRuler(engine)
                            }
                            Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                PillBtn("LIVE PHOTO " + if (engine.live) "ON" else "OFF", engine.live, Modifier.weight(1f)) {
                                    engine.live = !engine.live; engine.save(); engine.bind()
                                }
                                PillBtn("SETELAN", false, Modifier.weight(1f)) { showSettings = true; menuOpen = false }
                            }
                        }
                    }
                    Spacer(Modifier.height(14.dp))
                }
            }

            ZoomChips(engine, tick)
            Spacer(Modifier.height(14.dp))
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 32.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Thumb(engine.lastUri) { showGallery = true }
                Shutter(engine) { tick(); scope.launch { engine.shutter() } }
                Box(Modifier.size(48.dp).liquidGlass(CircleShape).clickable { tick(); engine.flip() }, contentAlignment = Alignment.Center) {
                    Icon24(Ic.FLIP)
                }
            }
            Spacer(Modifier.height(10.dp))
            ModeCapsule(engine, modesExpanded, onInteract = { modesExpanded = true; modeTouch++ }, onTick = tick)
        }

        if (engine.screenFlash) Box(Modifier.fillMaxSize().background(Color.White))

        if (showSettings) SettingsSheet(engine, Modifier.align(Alignment.BottomCenter)) {
            engine.save(); showSettings = false
        }
        if (showGallery) GalleryScreen { showGallery = false }
    }
}

// ================= KOMPONEN =================

@Composable
private fun MenuBtn(ic: Ic, label: String, value: String, active: Boolean, onClick: () -> Unit) {
    val c = if (active) Yellow else Color.White
    var pressed by remember { mutableStateOf(false) }
    val sc by animateFloatAsState(if (pressed) 0.92f else 1f, ui(), label = "menuPress")
    Column(
        Modifier.width(88.dp).graphicsLayer { scaleX = sc; scaleY = sc }.pointerInput(Unit) {
            detectTapGestures(onPress = { pressed = true; tryAwaitRelease(); pressed = false }, onTap = { onClick() })
        },
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        Box(
            Modifier.size(56.dp).liquidGlass(CircleShape).then(if (active) Modifier.background(Yellow.copy(0.18f)) else Modifier),
            contentAlignment = Alignment.Center
        ) { Icon24(ic, c, 26.dp) }
        Text(label, color = c, fontSize = 9.sp, letterSpacing = 0.8.sp, fontWeight = FontWeight.SemiBold)
        Text(value, color = c.copy(0.75f), fontSize = 8.sp, letterSpacing = 0.4.sp)
    }
}

@Composable
private fun PillBtn(text: String, active: Boolean, modifier: Modifier, onClick: () -> Unit) {
    Box(modifier.height(40.dp).liquidGlass(RoundedCornerShape(50)).clickable { onClick() }, contentAlignment = Alignment.Center) {
        Text(text, color = if (active) Yellow else Color.White, fontSize = 10.sp, letterSpacing = 0.8.sp, fontWeight = FontWeight.SemiBold)
    }
}

/** Penggaris eksposur horizontal kuning: geser kiri/kanan. */
@Composable
private fun ExposureRuler(engine: CameraEngine) {
    var acc by remember { mutableStateOf(0f) }
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(engine.expLabel() + " EV", color = Yellow, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        Box(
            Modifier.fillMaxWidth().height(44.dp).pointerInput(Unit) {
                detectHorizontalDragGestures { change, dx ->
                    change.consume()
                    acc -= dx
                    val s = 14.dp.toPx()
                    while (abs(acc) >= s) {
                        engine.setExposure(engine.exposureIndex + if (acc > 0) 1 else -1)
                        acc -= if (acc > 0) s else -s
                    }
                }
            }
        ) {
            Canvas(Modifier.fillMaxSize()) {
                val step = 14.dp.toPx()
                val cx = size.width / 2
                if (engine.expMax > engine.expMin) {
                    for (i in engine.expMin..engine.expMax) {
                        val x = cx + (i - engine.exposureIndex) * step
                        if (x < 0f || x > size.width) continue
                        val major = i % 3 == 0
                        val h = if (major) 18.dp.toPx() else 10.dp.toPx()
                        drawLine(Yellow.copy(if (major) 0.9f else 0.5f), Offset(x, size.height / 2 - h / 2),
                            Offset(x, size.height / 2 + h / 2), 1.5.dp.toPx(), StrokeCap.Round)
                    }
                }
                drawLine(Yellow, Offset(cx, 4.dp.toPx()), Offset(cx, size.height - 4.dp.toPx()), 2.5.dp.toPx(), StrokeCap.Round)
            }
        }
    }
}

/**
 * Kapsul mode: default menonjolkan VIDEO + PHOTO berdampingan. Geser/ketuk -> melebar
 * menampilkan TIME-LAPSE, SLO-MO, CINEMATIC, VIDEO, PHOTO, PORTRAIT, PANO.
 */
@Composable
private fun ModeCapsule(engine: CameraEngine, expanded: Boolean, onInteract: () -> Unit, onTick: () -> Unit) {
    val modes = Mode.values()
    val itemW = 80.dp
    val sel = modes.indexOf(engine.mode)
    val vid = modes.indexOf(Mode.VIDEO)
    val pho = modes.indexOf(Mode.PHOTO)
    val centerTarget = if (!expanded && (engine.mode == Mode.VIDEO || engine.mode == Mode.PHOTO)) (vid + pho) / 2f else sel.toFloat()
    val center = animateFloatAsState(centerTarget, ui(), label = "modeCenter")
    val screenW = LocalConfiguration.current.screenWidthDp.dp
    val width by animateDpAsState(if (expanded) screenW - 24.dp else itemW * 2 + 12.dp, ui(), label = "modeWidth")
    var drag by remember { mutableStateOf(0f) }

    Box(
        Modifier.width(width).height(44.dp)
            .liquidGlass(CircleShape, Color(0xFF1C1C1E).copy(alpha = 0.65f))
            .pointerInput(Unit) {
                detectHorizontalDragGestures(onDragStart = { drag = 0f }, onDragEnd = { drag = 0f }) { _, dx ->
                    drag += dx
                    if (abs(drag) > 32.dp.toPx()) {
                        onInteract()
                        val i = modes.indexOf(engine.mode) + if (drag < 0) 1 else -1
                        if (i in modes.indices) { onTick(); engine.selectMode(modes[i]) }
                        drag = 0f
                    }
                }
            },
        contentAlignment = Alignment.Center
    ) {
        // indikator kaca yang meluncur di belakang teks aktif
        Box(
            Modifier.width(itemW - 8.dp).height(34.dp)
                .graphicsLayer { translationX = (sel - center.value) * itemW.toPx() }
                .background(Color.White.copy(0.20f), CircleShape)
        )
        Row(
            Modifier.wrapContentWidth(Alignment.CenterHorizontally, unbounded = true)
                .graphicsLayer { translationX = (((modes.size - 1) / 2f) - center.value) * itemW.toPx() }
        ) {
            modes.forEach { m ->
                val isSel = m == engine.mode
                val sc by animateFloatAsState(if (isSel) 1.06f else 0.94f, ui(), label = "modeScale")
                Box(
                    Modifier.width(itemW).height(44.dp).clickable {
                        onTick(); onInteract(); engine.selectMode(m)
                    },
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        m.label, color = if (isSel) Yellow else Color.White.copy(0.82f),
                        fontSize = 11.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.3.sp, maxLines = 1,
                        modifier = Modifier.graphicsLayer { scaleX = sc; scaleY = sc }
                    )
                }
            }
        }
    }
}

private data class Chip(val label: String, val kind: Int, val z: Float, val camId: String?, val key: Float)

/** Pil lensa 0.6x / 1x / 2x (selalu tampil), aktif = 34.dp kuning di atas kaca putih 0.22. */
@Composable
private fun ZoomChips(engine: CameraEngine, onTick: () -> Unit) {
    val scope = rememberCoroutineScope()
    val ultraRatio = if (engine.defMinZ < 0.95f) engine.defMinZ else (engine.ultra?.ratio ?: 0.6f)
    val front = engine.facing == CameraSelector.LENS_FACING_FRONT
    val chips = buildList<Chip> {
        if (!front) add(Chip(fmt(ultraRatio) + "x", 0, ultraRatio, null, ultraRatio))
        add(Chip("1x", 1, 1f, null, 1f))
        add(Chip("2x", 2, 2f, null, 2f))
        val t = engine.teleRatio
        if (!front && t != null && t >= 2.5f) add(Chip(fmt(t) + "x", 2, t, null, t))
        engine.customLenses.filter { it.front == front }.forEach { l ->
            val n = l.label.toFloatOrNull()
            add(Chip(if (n != null) "${l.label}x" else l.label, 3, 1f, l.id, n ?: 1f))
        }
    }.sortedBy { it.key }

    val selected: Chip? = when {
        !front && engine.onUltra -> chips.firstOrNull { it.kind == 0 }
        engine.activeCamId != null -> chips.firstOrNull { it.camId == engine.activeCamId }
        else -> chips.filter { it.kind == 1 || it.kind == 2 }.minByOrNull { abs(it.z - engine.zoom) }
    }

    Row(
        Modifier.liquidGlass(RoundedCornerShape(50)).padding(horizontal = 4.dp, vertical = 3.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp), verticalAlignment = Alignment.CenterVertically
    ) {
        chips.forEach { c ->
            val sel = c == selected
            val sz by animateDpAsState(if (sel) 34.dp else 28.dp, ui(), label = "chip")
            val ts by animateFloatAsState(if (sel) 1.12f else 1f, ui(), label = "chipText")
            Box(
                Modifier.size(40.dp).clip(CircleShape).clickable {
                    onTick()
                    scope.launch {
                        when (c.kind) {
                            0 -> engine.switchToUltrawide()
                            3 -> c.camId?.let { engine.useCamera(it) }
                            else -> {
                                if (engine.directActive || engine.activeCamId != null || engine.physicalOverride != null) {
                                    engine.switchToMain(); delay(350)
                                }
                                engine.smoothZoomTo(c.z)
                            }
                        }
                    }
                },
                contentAlignment = Alignment.Center
            ) {
                Box(
                    Modifier.size(sz).background(if (sel) Color.White.copy(alpha = 0.22f) else Color.White.copy(alpha = 0.06f), CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        if (sel && (c.kind == 1 || c.kind == 2) && abs(c.z - engine.zoom) > 0.05f) fmt(engine.zoom) + "x" else c.label,
                        color = if (sel) Yellow else Color.White,
                        fontSize = 11.sp, fontWeight = if (sel) FontWeight.Bold else FontWeight.Medium, maxLines = 1,
                        modifier = Modifier.graphicsLayer { scaleX = ts; scaleY = ts }
                    )
                }
            }
        }
    }
}

private fun fmt(v: Float): String {
    val r = (v * 10).roundToInt() / 10f
    return if (r == r.toInt().toFloat()) r.toInt().toString() else r.toString()
}

@Composable
private fun Shutter(engine: CameraEngine, onClick: () -> Unit) {
    val rec = engine.recordingNow
    val videoMode = engine.mode.isVideo
    var pressed by remember { mutableStateOf(false) }
    val press by animateFloatAsState(if (pressed) 0.92f else 1f, ui(), label = "press")
    val inner by animateDpAsState(if (rec) 28.dp else 62.dp, ui(), label = "inner")
    val corner by animateDpAsState(if (rec) 8.dp else 31.dp, ui(), label = "corner")
    Box(
        Modifier.size(78.dp).graphicsLayer { scaleX = press; scaleY = press }.liquidGlass(CircleShape)
            .pointerInput(Unit) {
                detectTapGestures(onPress = { pressed = true; tryAwaitRelease(); pressed = false }, onTap = { onClick() })
            },
        contentAlignment = Alignment.Center
    ) {
        Box(
            Modifier.size(inner).clip(RoundedCornerShape(corner)).background(
                if (videoMode || rec) Brush.radialGradient(listOf(Color(0xFFFF6B60), Red, Color(0xFFD62B20)))
                else Brush.radialGradient(listOf(Color.White, Color(0xFFF7F7FA), Color(0xFFDCDCE6)))
            )
        )
    }
}

@Composable
private fun Thumb(uri: Uri?, onClick: () -> Unit) {
    val ctx = LocalContext.current
    var bmp by remember(uri) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(uri) {
        if (uri != null) bmp = withContext(Dispatchers.IO) {
            val vid = ctx.contentResolver.getType(uri)?.startsWith("video") == true
            loadThumb(ctx, Media(uri, vid, "", 0, null), 160)
        }
    }
    Box(
        Modifier.size(48.dp).clip(CircleShape)
            .background(Brush.linearGradient(listOf(Color(0xFFFFD29A), Color(0xFFD9627A), Color(0xFF2A2250))))
            .border(1.dp, Brush.linearGradient(0f to Color.White.copy(0.65f), 0.5f to Color.White.copy(0.05f), 1f to Color.White.copy(0.30f)), CircleShape)
            .clickable { onClick() }
    ) {
        bmp?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
    }
}

@Composable
private fun GridOverlay() {
    Canvas(Modifier.fillMaxSize()) {
        val c = Color.White.copy(0.30f)
        val hw = 0.5.dp.toPx()
        for (i in 1..2) {
            drawLine(c, Offset(size.width * i / 3, 0f), Offset(size.width * i / 3, size.height), hw)
            drawLine(c, Offset(0f, size.height * i / 3), Offset(size.width, size.height * i / 3), hw)
        }
    }
}

@Composable
private fun LevelOverlay(rollProvider: () -> Float, isLevel: Boolean) {
    Canvas(Modifier.fillMaxSize()) {
        val roll = rollProvider()
        if (abs(roll) > 25f || abs(GlassTilt.y) > 0.85f) return@Canvas
        val c = Offset(size.width / 2, size.height / 2)
        val half = 110.dp.toPx(); val inner = 70.dp.toPx(); val sw = 2.dp.toPx()
        if (isLevel) {
            drawLine(Yellow, Offset(c.x - half, c.y), Offset(c.x + half, c.y), sw, StrokeCap.Round)
        } else {
            val w = Color.White.copy(0.75f)
            drawLine(w, Offset(c.x - half, c.y), Offset(c.x - inner, c.y), sw, StrokeCap.Round)
            drawLine(w, Offset(c.x + inner, c.y), Offset(c.x + half, c.y), sw, StrokeCap.Round)
            rotate(-roll, c) {
                drawLine(w, Offset(c.x - 28.dp.toPx(), c.y), Offset(c.x + 28.dp.toPx(), c.y), sw, StrokeCap.Round)
            }
        }
    }
}

@Composable
private fun FocusExposureSlider(engine: CameraEngine, p: Offset, onTouch: () -> Unit) {
    val h = 112.dp
    var acc by remember { mutableStateOf(0f) }
    Box(
        Modifier.offset { IntOffset((p.x + 50.dp.toPx()).roundToInt(), (p.y - h.toPx() / 2).roundToInt()) }
            .width(32.dp).height(h)
            .pointerInput(Unit) {
                detectVerticalDragGestures { change, dy ->
                    change.consume(); onTouch()
                    acc -= dy
                    if (abs(acc) > 14.dp.toPx()) {
                        engine.setExposure(engine.exposureIndex + if (acc > 0) 1 else -1); acc = 0f
                    }
                }
            }
    ) {
        Box(Modifier.align(Alignment.TopCenter).width(2.dp).height(h).background(Yellow.copy(0.55f)))
        val frac = if (engine.expMax > engine.expMin)
            (engine.expMax - engine.exposureIndex).toFloat() / (engine.expMax - engine.expMin) else 0.5f
        Box(Modifier.align(Alignment.TopCenter).offset(y = (h - 24.dp) * frac).background(Color(0x66000000), CircleShape)) {
            Icon24(Ic.SUN, Yellow, 24.dp)
        }
    }
}

// ================= SETELAN =================

@Composable
private fun SettingsSheet(engine: CameraEngine, modifier: Modifier, onClose: () -> Unit) {
    val scope = rememberCoroutineScope()
    var dbg by remember { mutableStateOf("") }
    LaunchedEffect(Unit) { while (true) { dbg = engine.fxStats(); delay(500) } }
    Column(
        modifier.fillMaxWidth().imePadding().padding(12.dp).navigationBarsPadding()
            .clip(RoundedCornerShape(28.dp)).background(Color(0xE61C1C1E))
            .liquidGlass(RoundedCornerShape(28.dp)).padding(18.dp)
    ) {
        Row(Modifier.fillMaxWidth().padding(bottom = 10.dp), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("Setelan uiCam", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 17.sp)
            Text("Selesai", color = Yellow, modifier = Modifier.clickable { onClose() })
        }
        Column(
            Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            ToggleRow("Grid 3×3", engine.grid) { engine.grid = it }
            ToggleRow("Level horizon", engine.levelOn) { engine.levelOn = it }
            ToggleRow("Cerminkan kamera depan", engine.mirrorFront) { engine.mirrorFront = it }
            ChoiceRow("Timer", if (engine.timer == 0) "Mati" else "${engine.timer} dtk") {
                engine.timer = when (engine.timer) { 0 -> 3; 3 -> 10; else -> 0 }
            }
            ChoiceRow("Ukuran foto", engine.ratio.label) {
                engine.ratio = Ratio.values()[(engine.ratio.ordinal + 1) % Ratio.values().size]; engine.bind()
            }
            ChoiceRow("Format video", formatLabel(engine)) { engine.cycleVideoFormat() }
            ChoiceRow("Kecepatan kedip flash", listOf("Pelan", "Sedang", "Cepat")[engine.flashSpeed]) {
                engine.flashSpeed = (engine.flashSpeed + 1) % 3
            }

            SectionTitle("Stabilizer")
            ChoiceRow("Level stabilizer", engine.stabLevel.label) { engine.cycleStab() }
            ChoiceRow("Strategi hardware", engine.stabMode.label) {
                engine.stabMode = StabMode.values()[(engine.stabMode.ordinal + 1) % StabMode.values().size]; engine.bind()
            }
            ToggleRow("Balik arah kompensasi gyro", engine.gyroInvert) { engine.gyroInvert = it }
            ChoiceRow("Rotasi output GL", if (engine.fxRotation < 0) "Otomatis" else "${engine.fxRotation}°") { engine.cycleFxRotation() }
            Text(
                "Didukung HP: OIS ${if (engine.hasOis) "ya" else "tidak"} · mode EIS: " +
                    engine.stabModes.joinToString(",").ifEmpty { "-" },
                color = Color.White.copy(0.6f), fontSize = 12.sp
            )
            Text(
                "Aktif di kamera: ${engine.stabDiag} · terpasang: ${if (engine.stabActive) "ya" else "belum"}",
                color = Color.White.copy(0.6f), fontSize = 12.sp
            )
            Text("Pipeline: ${engine.stabPipeline}", color = Color.White.copy(0.6f), fontSize = 12.sp)
            Text(dbg, color = Color(0xFF7DD3FC), fontSize = 11.sp)
            Text(
                "Gyro dikompensasi di pipeline OpenGL sehingga preview dan file video ikut stabil. " +
                    "Kalau arah terasa terbalik, aktifkan \"Balik arah\"; kalau sumbu tertukar, ubah \"Rotasi output GL\".",
                color = Color.White.copy(0.4f), fontSize = 11.sp
            )

            SectionTitle("Flash")
            Text("Unit flash terdeteksi: ${if (engine.hasFlash) "ya" else "TIDAK"}", color = Color.White.copy(0.6f), fontSize = 12.sp)
            ChoiceRow("Uji flash", "Nyalakan 1,5 dtk") { scope.launch { engine.testFlash() } }
            Text("Saat flash ON, Live Photo dilewati untuk foto itu (flash tidak bisa bersamaan dengan rekaman).",
                color = Color.White.copy(0.4f), fontSize = 11.sp)

            SectionTitle("Bokeh & gaya warna")
            Text(
                "Sumber bokeh: ${engine.bokehSource} · bawaan HP: ${if (engine.bokehAvailable) "tersedia" else "tidak tersedia"}",
                color = Color.White.copy(0.6f), fontSize = 12.sp
            )
            ChoiceRow("Aperture bokeh", CameraEngine.apertureNames[engine.bokehLevel]) { engine.cycleBokeh() }
            ChoiceRow("Gaya warna", CameraEngine.styleNames[engine.styleIdx]) { engine.setStyle(engine.styleIdx + 1) }

            SectionTitle("Lensa ultrawide")
            Text(
                "Jalur: " + when {
                    engine.defMinZ < 0.95f -> "A (zoom logis ${engine.defMinZ}×)"
                    engine.ultra?.openable == true -> "B (Camera ID ${engine.ultra?.id})"
                    engine.ultra != null -> "C (physical camera ${engine.ultra?.id})"
                    else -> "tidak ditemukan"
                },
                color = Color.White.copy(0.75f), fontSize = 12.sp
            )
            Text(engine.lensDump.ifEmpty { "Belum ada data kamera" }, color = Color.White.copy(0.6f), fontSize = 11.sp)
            ChoiceRow("Uji pindah ke ultrawide", "Jalankan") { scope.launch { engine.switchToUltrawide() } }
            ChoiceRow("Uji buka langsung (Camera2)", "ID ${engine.ultra?.id ?: "-"}") {
                scope.launch { engine.ultra?.let { engine.openDirect(it.id) } }
            }
            LensManager(engine)

            Text("uiCam beta v0.1.8", color = Color.White.copy(0.4f), fontSize = 12.sp)
        }
    }
}

@Composable
private fun SectionTitle(t: String) {
    Text(t, color = Yellow, fontWeight = FontWeight.Bold, fontSize = 13.sp, modifier = Modifier.padding(top = 6.dp))
}

@Composable
private fun LensManager(engine: CameraEngine) {
    var idIn by remember { mutableStateOf("") }
    var labIn by remember { mutableStateOf("") }
    Text("Tambah lensa manual (Camera ID dari daftar di atas):", color = Color.White.copy(0.5f), fontSize = 11.sp)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Field("ID", idIn, 70.dp) { idIn = it }
        Field("Label (mis. 0.6)", labIn, 140.dp) { labIn = it }
        Text("Tambah", color = Yellow, fontSize = 13.sp, fontWeight = FontWeight.Bold, modifier = Modifier.clickable {
            if (idIn.isNotBlank() && labIn.isNotBlank()) {
                engine.addLens(labIn.trim(), idIn.trim(), engine.facing == CameraSelector.LENS_FACING_FRONT)
                idIn = ""; labIn = ""
            }
        }.padding(8.dp))
    }
    engine.customLenses.toList().forEach { l ->
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("${l.label} → ID ${l.id} (${if (l.front) "depan" else "belakang"})", color = Color.White, fontSize = 13.sp)
            Text("Hapus", color = Color(0xFFFF453A), fontSize = 13.sp, modifier = Modifier.clickable { engine.removeLens(l) })
        }
    }
}

@Composable
private fun Field(hint: String, value: String, w: Dp, onChange: (String) -> Unit) {
    Box(Modifier.width(w).liquidGlass(RoundedCornerShape(10.dp)).padding(horizontal = 10.dp, vertical = 8.dp)) {
        if (value.isEmpty()) Text(hint, color = Color.White.copy(0.4f), fontSize = 13.sp)
        BasicTextField(
            value = value, onValueChange = onChange, singleLine = true,
            textStyle = TextStyle(color = Color.White, fontSize = 13.sp),
            cursorBrush = SolidColor(Color.White)
        )
    }
}

@Composable
private fun ToggleRow(label: String, value: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, color = Color.White, fontSize = 15.sp)
        Switch(checked = value, onCheckedChange = onChange)
    }
}

@Composable
private fun ChoiceRow(label: String, value: String, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable { onClick() }.padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, color = Color.White, fontSize = 15.sp)
        Text(value, color = Yellow, fontSize = 15.sp)
    }
}
