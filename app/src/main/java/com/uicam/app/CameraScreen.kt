package com.uicam.app

import android.graphics.Bitmap
import android.net.Uri
import android.widget.Toast
import androidx.camera.core.CameraSelector
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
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
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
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
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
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
import kotlin.math.roundToInt

private val Yellow = Color(0xFFFFD60A)
private val Red = Color(0xFFFF3B30)

/** Pegas UI utama (pil lensa, wheel mode, rana). */
private fun <T> springUi() = spring<T>(dampingRatio = 0.72f, stiffness = 380f)

/** Pegas iOS untuk pop-out menu dan haptic-linked motion. */
private fun <T> ios() = spring<T>(dampingRatio = Spring.DampingRatioLowBouncy, stiffness = Spring.StiffnessMediumLow)

// ================= LIQUID GLASS =================

/**
 * Material kaca cair: alas putih 0.14, gradasi translusen, pantulan hangat/dingin di tepi,
 * pita specular yang bergeser mengikuti kemiringan HP (GlassTilt, hanya fase draw),
 * border spekular (putih 0.45 kiri-atas -> transparan -> putih 0.20 kanan-bawah), bayangan lembut.
 */
fun Modifier.liquidGlass(shape: Shape = RoundedCornerShape(22.dp)): Modifier =
    this.shadow(8.dp, shape, clip = false, ambientColor = Color(0x33000000), spotColor = Color(0x40000000))
        .clip(shape)
        .background(Color.White.copy(alpha = 0.14f))
        .background(Brush.linearGradient(listOf(Color.White.copy(0.22f), Color.Transparent, Color.White.copy(0.10f))))
        .background(
            Brush.horizontalGradient(
                0f to Color(0x33FFBE96), 0.2f to Color.Transparent,
                0.8f to Color.Transparent, 1f to Color(0x3396B4FF)
            )
        )
        .drawBehind {
            val cx = size.width * (0.5f + GlassTilt.x * 0.7f)
            val w = size.width * 0.45f
            drawRect(
                Brush.linearGradient(
                    colors = listOf(Color.Transparent, Color.White.copy(0.18f), Color.Transparent),
                    start = Offset(cx - w, 0f), end = Offset(cx + w, size.height)
                )
            )
        }
        .border(
            1.dp,
            Brush.linearGradient(0f to Color.White.copy(0.45f), 0.5f to Color.Transparent, 1f to Color.White.copy(0.20f)),
            shape
        )

fun Modifier.glass(shape: Shape = RoundedCornerShape(22.dp)): Modifier = liquidGlass(shape)

@Composable
fun LiquidGlassSurface(
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(22.dp),
    glow: Boolean = false,
    content: @Composable BoxScope.() -> Unit
) {
    Box(modifier.liquidGlass(shape)) {
        // pendar pembiasan lembut (blur kecil & statis, bukan blur di atas preview)
        if (glow) Box(
            Modifier.align(Alignment.TopStart).offset(x = (-24).dp, y = (-24).dp).size(120.dp)
                .blur(26.dp).background(Color.White.copy(0.16f), CircleShape)
        )
        content()
    }
}

// ================= IKON =================

enum class Ic { BOLT, LIVE, TIMER, EXPOSURE, ASPECT, UP, DOWN, FLIP, SUN, STAB }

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
            Ic.ASPECT -> drawRoundRect(color, p(4f, 5f), Size(16f * s, 14f * s), CornerRadius(2.5f * s), style = st)
            Ic.UP -> drawPath(poly(false, 6f, 15f, 12f, 9f, 18f, 15f), color, style = st)
            Ic.DOWN -> drawPath(poly(false, 6f, 9f, 12f, 15f, 18f, 9f), color, style = st)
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
        }
    }
}

private fun flashLabel(f: FlashMode) = when (f) { FlashMode.OFF -> "Mati"; FlashMode.AUTO -> "Auto"; FlashMode.ON -> "Nyala" }
private fun nextFlash(f: FlashMode) = FlashMode.values()[(f.ordinal + 1) % 3]
private fun qualityLabel(q: Int) = listOf("720p", "1080p", "4K")[q.coerceIn(0, 2)]

// ================= LAYAR UTAMA =================

@Composable
fun CameraScreen(engine: CameraEngine, gyro: GyroStab) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val haptic = LocalHapticFeedback.current
    val level = remember { LevelSensor(ctx) }
    var showSettings by remember { mutableStateOf(false) }
    var showGallery by remember { mutableStateOf(false) }
    var menuOpen by remember { mutableStateOf(false) }
    var focusPt by remember { mutableStateOf<Offset?>(null) }
    var focusKey by remember { mutableIntStateOf(0) }
    val tick = { haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove) }

    // Hybrid Gyro-EIS aktif di SEMUA mode selama level = GYRO+
    DisposableEffect(engine.gyroOn) {
        gyro.invert = engine.gyroInvert
        if (engine.gyroOn && gyro.available) gyro.start()
        onDispose { gyro.stop() }
    }
    LaunchedEffect(engine.gyroInvert) { gyro.invert = engine.gyroInvert }
    DisposableEffect(Unit) { level.start(); onDispose { level.stop() } }
    LaunchedEffect(focusPt, focusKey) { if (focusPt != null) { delay(2400); focusPt = null } }
    LaunchedEffect(engine.message) {
        engine.message?.let { Toast.makeText(ctx, it, Toast.LENGTH_LONG).show(); engine.message = null }
    }
    LaunchedEffect(engine.bindCount, engine.stabLevel) {
        if (engine.stabLevel == StabLevel.EIS || (engine.stabLevel == StabLevel.GYRO && !gyro.available)) {
            delay(2500)
            if (!engine.stabActive) Toast.makeText(ctx, "Stabilizer belum terpasang. " + engine.stabHint(), Toast.LENGTH_LONG).show()
        }
    }
    val isLevel by remember { derivedStateOf { engine.levelOn && abs(level.roll) < 1f && abs(GlassTilt.y) < 0.85f } }
    LaunchedEffect(isLevel) { if (isLevel) tick() }

    Box(Modifier.fillMaxSize().background(Color.Black)) {

        // ===== viewfinder =====
        val full = engine.ratio == Ratio.FULL
        val pvMod = if (full) Modifier.fillMaxSize()
        else Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(top = 64.dp)
            .fillMaxWidth().aspectRatio(engine.ratio.w.toFloat() / engine.ratio.h.toFloat())
        Box(pvMod.clip(RoundedCornerShape(if (full) 0.dp else 20.dp)).background(Color(0xFF111111))) {
            AndroidView(
                factory = { engine.previewView },
                modifier = Modifier.fillMaxSize().graphicsLayer {
                    val g = engine.gyroOn && gyro.available
                    val sc = if (g) 1.12f else 1f          // overscan crop 1.12
                    scaleX = sc; scaleY = sc
                    if (g) {
                        translationX = gyro.nx * size.width
                        translationY = gyro.ny * size.height
                        rotationZ = gyro.roll
                    }
                    if (engine.facing == CameraSelector.LENS_FACING_FRONT && !engine.mirrorFront) scaleX = -sc
                }
            )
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

        // scrim
        Box(Modifier.align(Alignment.TopCenter).fillMaxWidth().height(150.dp)
            .background(Brush.verticalGradient(listOf(Color(0x66000000), Color.Transparent))))
        Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(360.dp)
            .background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xC7080614)))))

        // ===== top bar =====
        Column(Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(horizontal = 16.dp, vertical = 8.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(46.dp).liquidGlass(CircleShape).clickable { engine.flash = nextFlash(engine.flash) },
                    contentAlignment = Alignment.Center) {
                    Icon24(Ic.BOLT, if (engine.flash != FlashMode.OFF) Yellow else Color.White)
                }
                // kapsul status: Stabilizer + resolusi + panah menu
                val lit = when (engine.stabLevel) {
                    StabLevel.OFF -> false
                    StabLevel.EIS -> engine.stabActive
                    StabLevel.GYRO -> engine.stabActive || gyro.available
                }
                Row(
                    Modifier.height(44.dp).liquidGlass(RoundedCornerShape(22.dp)).padding(horizontal = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        Modifier.height(36.dp).clip(RoundedCornerShape(18.dp)).clickable {
                            tick(); engine.cycleStab()
                            if (engine.stabLevel == StabLevel.GYRO && !gyro.available)
                                Toast.makeText(ctx, "HP tidak punya sensor gyro; GYRO+ hanya memakai EIS hardware.", Toast.LENGTH_LONG).show()
                        }.padding(horizontal = 8.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Icon24(Ic.STAB, if (lit) Yellow else if (engine.stabOn) Color.White.copy(0.6f) else Color.White.copy(0.45f), 20.dp)
                        if (engine.stabOn) Text(engine.stabLevel.label, color = Yellow, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                    }
                    Text(
                        qualityLabel(engine.videoQuality) + " • ${engine.effectiveFps}",
                        color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(horizontal = 4.dp)
                    )
                    Box(Modifier.size(36.dp).clip(CircleShape).clickable { menuOpen = !menuOpen }, contentAlignment = Alignment.Center) {
                        Icon24(if (menuOpen) Ic.UP else Ic.DOWN, size = 20.dp)
                    }
                }
                Box(Modifier.size(46.dp).liquidGlass(CircleShape).clickable { engine.live = !engine.live; engine.save(); engine.bind() },
                    contentAlignment = Alignment.Center) {
                    Icon24(Ic.LIVE, if (engine.live) Yellow else Color.White)
                }
            }
            if (engine.recordingNow)
                Text("● REC", color = Red, fontWeight = FontWeight.Bold, fontSize = 13.sp,
                    modifier = Modifier.align(Alignment.CenterHorizontally).padding(top = 10.dp).liquidGlass(CircleShape)
                        .padding(horizontal = 12.dp, vertical = 4.dp))
            AnimatedVisibility(
                visible = menuOpen,
                enter = fadeIn(ios()) + scaleIn(ios(), initialScale = 0.88f, transformOrigin = TransformOrigin(0.5f, 0f)),
                exit = fadeOut(ios()) + scaleOut(ios(), targetScale = 0.9f, transformOrigin = TransformOrigin(0.5f, 0f))
            ) {
                Column {
                    Spacer(Modifier.height(12.dp))
                    LiquidGlassSurface(Modifier.fillMaxWidth(), RoundedCornerShape(32.dp), glow = true) {
                        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                Tile(Modifier.weight(1f), Ic.BOLT, "Flash", flashLabel(engine.flash), engine.flash != FlashMode.OFF) {
                                    engine.flash = nextFlash(engine.flash)
                                }
                                Tile(Modifier.weight(1f), Ic.LIVE, "Live Photo", if (engine.live) "Aktif" else "Mati", engine.live) {
                                    engine.live = !engine.live; engine.save(); engine.bind()
                                }
                                Tile(Modifier.weight(1f), Ic.TIMER, "Timer", if (engine.timer == 0) "Mati" else "${engine.timer}s", engine.timer != 0) {
                                    engine.timer = when (engine.timer) { 0 -> 3; 3 -> 10; else -> 0 }; engine.save()
                                }
                            }
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                Tile(Modifier.weight(1f), Ic.ASPECT, "Rasio", engine.ratio.label, false) {
                                    engine.ratio = Ratio.values()[(engine.ratio.ordinal + 1) % Ratio.values().size]; engine.bind()
                                }
                                Tile(Modifier.weight(1f), Ic.STAB, "Stabilizer", engine.stabLevel.label, engine.stabOn) {
                                    engine.cycleStab()
                                }
                                Tile(Modifier.weight(1f), Ic.SUN, "Setelan", "Lainnya", false) {
                                    showSettings = true; menuOpen = false
                                }
                            }
                            Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                Icon24(Ic.SUN, if (engine.exposureIndex != 0) Yellow else Color.White, 20.dp)
                                if (engine.expMax > engine.expMin) {
                                    Slider(
                                        value = engine.exposureIndex.toFloat(),
                                        onValueChange = { engine.setExposure(it.roundToInt()) },
                                        valueRange = engine.expMin.toFloat()..engine.expMax.toFloat(),
                                        steps = (engine.expMax - engine.expMin - 1).coerceAtLeast(0),
                                        modifier = Modifier.weight(1f),
                                        colors = SliderDefaults.colors(
                                            thumbColor = Yellow, activeTrackColor = Yellow,
                                            inactiveTrackColor = Color.White.copy(0.3f),
                                            activeTickColor = Color.Transparent, inactiveTickColor = Color.Transparent
                                        )
                                    )
                                } else {
                                    Text("Eksposur tidak didukung kamera ini", color = Color.White.copy(0.6f), fontSize = 12.sp,
                                        modifier = Modifier.weight(1f))
                                }
                                Text(engine.expLabel(), color = Yellow, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }
                }
            }
        }

        // ===== bawah: pil lensa, kontrol, wheel mode =====
        Column(
            Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 10.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            ZoomChips(engine, tick)
            Spacer(Modifier.height(14.dp))
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 32.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Thumb(engine.lastUri) { showGallery = true }
                Shutter(engine) { tick(); scope.launch { engine.shutter() } }
                Box(Modifier.size(48.dp).liquidGlass(CircleShape).clickable { engine.flip() }, contentAlignment = Alignment.Center) {
                    Icon24(Ic.FLIP)
                }
            }
            Spacer(Modifier.height(8.dp))
            ModeWheel(engine, tick)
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
private fun Tile(modifier: Modifier, ic: Ic, label: String, value: String, active: Boolean, onClick: () -> Unit) {
    val c = if (active) Yellow else Color.White
    Column(
        modifier.height(88.dp).liquidGlass(RoundedCornerShape(24.dp))
            .then(if (active) Modifier.background(Yellow.copy(0.20f)) else Modifier)
            .clickable { onClick() },
        verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Icon24(ic, c, 26.dp)
        Spacer(Modifier.height(6.dp))
        Text(label, color = c, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
        Text(value, color = c.copy(0.85f), fontSize = 11.sp)
    }
}

@Composable
private fun ModeWheel(engine: CameraEngine, onTick: () -> Unit) {
    val modes = Mode.values()
    val itemW = 84.dp
    val sel = modes.indexOf(engine.mode)
    val shift = animateFloatAsState(((modes.size - 1) / 2f) - sel, springUi(), label = "wheel")
    var drag by remember { mutableStateOf(0f) }
    Box(
        Modifier.fillMaxWidth().height(44.dp).pointerInput(Unit) {
            detectHorizontalDragGestures(onDragStart = { drag = 0f }, onDragEnd = { drag = 0f }) { _, dx ->
                drag += dx
                if (abs(drag) > 36.dp.toPx()) {
                    val i = modes.indexOf(engine.mode) + if (drag < 0) 1 else -1
                    if (i in modes.indices) { onTick(); engine.selectMode(modes[i]) }
                    drag = 0f
                }
            }
        },
        contentAlignment = Alignment.Center
    ) {
        // pil kaca indikator
        Box(Modifier.width(itemW).height(34.dp).liquidGlass(RoundedCornerShape(17.dp)))
        Row(
            Modifier.wrapContentWidth(Alignment.CenterHorizontally, unbounded = true)
                .graphicsLayer { translationX = shift.value * itemW.toPx() }
        ) {
            modes.forEach { m ->
                val isSel = m == engine.mode
                val sc by animateFloatAsState(if (isSel) 1.08f else 0.9f, springUi(), label = "modeScale")
                Box(
                    Modifier.width(itemW).height(44.dp).clickable { onTick(); engine.selectMode(m) },
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        m.label, color = if (isSel) Yellow else Color.White.copy(0.78f),
                        fontSize = 12.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.6.sp,
                        modifier = Modifier.graphicsLayer { scaleX = sc; scaleY = sc }
                    )
                }
            }
        }
    }
}

private data class Chip(val label: String, val kind: Int, val z: Float, val camId: String?, val key: Float)

@Composable
private fun ZoomChips(engine: CameraEngine, onTick: () -> Unit) {
    val scope = rememberCoroutineScope()
    val ultraLabel = if (engine.defMinZ < 0.95f) fmt(engine.defMinZ) else fmt(engine.ultra?.ratio ?: 0.6f)
    val ultraKey = if (engine.defMinZ < 0.95f) engine.defMinZ else (engine.ultra?.ratio ?: 0.6f)
    val front = engine.facing == CameraSelector.LENS_FACING_FRONT
    val chips = buildList<Chip> {
        if (!front) add(Chip(ultraLabel, 0, ultraKey, null, ultraKey))   // 0.6x SELALU tampil
        add(Chip("1×", 1, 1f, null, 1f))
        add(Chip("2×", 2, 2f, null, 2f))
        val t = engine.teleRatio
        if (!front && t != null && t >= 2.5f) add(Chip(fmt(t) + "×", 2, t, null, t))
        engine.customLenses.filter { it.front == front }.forEach { l ->
            val n = l.label.toFloatOrNull()
            add(Chip(if (n != null) "${l.label}×" else l.label, 3, 1f, l.id, n ?: 1f))
        }
    }.sortedBy { it.key }

    val selected: Chip? = when {
        !front && engine.onUltra -> chips.firstOrNull { it.kind == 0 }
        engine.activeCamId != null -> chips.firstOrNull { it.camId == engine.activeCamId }
        else -> chips.filter { it.kind == 1 || it.kind == 2 }.minByOrNull { abs(it.z - engine.zoom) }
    }

    Row(
        Modifier.liquidGlass(RoundedCornerShape(50)).padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically
    ) {
        chips.forEach { c ->
            val sel = c == selected
            val sz by animateFloatAsState(if (sel) 52f else 44f, springUi(), label = "chip")
            val ts by animateFloatAsState(if (sel) 1.18f else 1f, springUi(), label = "chipText")
            Box(
                Modifier.size(sz.dp).clip(CircleShape)
                    .background(if (sel) Color(0x80100A1E) else Color.Transparent)
                    .clickable {
                        onTick()
                        scope.launch {
                            when (c.kind) {
                                0 -> engine.switchToUltrawide()
                                3 -> c.camId?.let { engine.useCamera(it) }
                                else -> {
                                    if (engine.activeCamId != null || engine.physicalOverride != null) {
                                        engine.switchToMain(); delay(350)
                                    }
                                    engine.smoothZoomTo(c.z)
                                }
                            }
                        }
                    },
                contentAlignment = Alignment.Center
            ) {
                Text(
                    if (sel && (c.kind == 1 || c.kind == 2) && abs(c.z - engine.zoom) > 0.05f) fmt(engine.zoom) + "×" else c.label,
                    color = if (sel) Yellow else Color.White,
                    fontSize = 13.sp, fontWeight = FontWeight.Bold,
                    modifier = Modifier.graphicsLayer { scaleX = ts; scaleY = ts }
                )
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
    val press by animateFloatAsState(if (pressed) 0.92f else 1f, springUi(), label = "press")
    val inner by animateDpAsState(if (rec) 30.dp else 62.dp, springUi(), label = "inner")
    val corner by animateDpAsState(if (rec) 10.dp else 31.dp, springUi(), label = "corner")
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
                else Brush.radialGradient(listOf(Color.White, Color(0xFFF2F2F6), Color(0xFFD9D9E3)))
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
    Box(Modifier.size(48.dp).liquidGlass(CircleShape).padding(2.dp).clip(CircleShape)
        .background(Brush.linearGradient(listOf(Color(0xFFFFD29A), Color(0xFFD9627A), Color(0xFF2A2250))))
        .clickable { onClick() }) {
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
            ChoiceRow("Kualitas video", listOf("HD 720p", "FHD 1080p", "4K")[engine.videoQuality]) {
                engine.videoQuality = (engine.videoQuality + 1) % 3; engine.bind()
            }
            ChoiceRow("Frame rate video", "${engine.videoFps} fps") {
                engine.videoFps = if (engine.videoFps == 30) 60 else 30; engine.bind()
            }
            ChoiceRow("Kecepatan kedip flash", listOf("Pelan", "Sedang", "Cepat")[engine.flashSpeed]) {
                engine.flashSpeed = (engine.flashSpeed + 1) % 3
            }

            SectionTitle("Stabilizer")
            ChoiceRow("Level stabilizer", engine.stabLevel.label) { engine.cycleStab() }
            ChoiceRow("Strategi hardware", engine.stabMode.label) {
                engine.stabMode = StabMode.values()[(engine.stabMode.ordinal + 1) % StabMode.values().size]; engine.bind()
            }
            ToggleRow("Balik arah kompensasi gyro", engine.gyroInvert) { engine.gyroInvert = it }
            Text(
                "Didukung HP: OIS ${if (engine.hasOis) "ya" else "tidak"} · mode EIS: " +
                    engine.stabModes.joinToString(",").ifEmpty { "-" },
                color = Color.White.copy(0.6f), fontSize = 12.sp
            )
            Text(
                "Aktif di kamera: ${engine.stabDiag} · terpasang: ${if (engine.stabActive) "ya" else "belum"}",
                color = Color.White.copy(0.6f), fontSize = 12.sp
            )
            Text(
                "EIS=2 berarti preview stabilization aktif. GYRO+ = EIS hardware + gyro virtual crop 1.12× di viewfinder. " +
                    "Kalau gerakan kompensasi terasa berlawanan, aktifkan \"Balik arah\".",
                color = Color.White.copy(0.4f), fontSize = 11.sp
            )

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
            LensManager(engine)

            Text(
                "Bokeh potret: " + if (engine.bokehAvailable) "didukung" else "tidak didukung HP ini",
                color = Color.White.copy(0.6f), fontSize = 12.sp
            )
            Text("uiCam beta v0.1.4", color = Color.White.copy(0.4f), fontSize = 12.sp)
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
