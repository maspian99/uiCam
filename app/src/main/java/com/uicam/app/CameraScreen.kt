package com.uicam.app

import android.graphics.Bitmap
import android.net.Uri
import android.widget.Toast
import androidx.camera.core.CameraSelector
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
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

/** Efek "liquid glass": gradasi tembus pandang + tepi berkilau. */
fun Modifier.glass(shape: Shape = RoundedCornerShape(22.dp)): Modifier =
    this.clip(shape)
        .background(Brush.verticalGradient(listOf(Color.White.copy(0.30f), Color.White.copy(0.10f))))
        .border(
            1.dp,
            Brush.verticalGradient(listOf(Color.White.copy(0.70f), Color.White.copy(0.06f), Color.White.copy(0.30f))),
            shape
        )

@Composable
fun CameraScreen(engine: CameraEngine, gyro: GyroStab) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var showSettings by remember { mutableStateOf(false) }
    var showGallery by remember { mutableStateOf(false) }
    var focusPt by remember { mutableStateOf<Offset?>(null) }

    DisposableEffect(engine.softwareStabActive) {
        if (engine.softwareStabActive && gyro.available) gyro.start()
        onDispose { gyro.stop() }
    }
    LaunchedEffect(focusPt) { if (focusPt != null) { delay(900); focusPt = null } }
    LaunchedEffect(engine.message) {
        engine.message?.let { Toast.makeText(ctx, it, Toast.LENGTH_LONG).show(); engine.message = null }
    }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {

            // ===== bar atas =====
            Row(
                Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                GlassPill(
                    text = "⚡ " + when (engine.flash) { FlashMode.OFF -> "Mati"; FlashMode.AUTO -> "Auto"; FlashMode.ON -> "Nyala" },
                    active = engine.flash != FlashMode.OFF
                ) { engine.flash = FlashMode.values()[(engine.flash.ordinal + 1) % 3] }
                GlassPill(text = engine.stabLabel, active = engine.stabOn) {
                    engine.stabOn = !engine.stabOn; engine.bind()
                }
                GlassPill(text = "◉ LIVE", active = engine.live) { engine.live = !engine.live; engine.save() }
                GlassPill(text = "⚙", active = showSettings) { showSettings = !showSettings }
            }

            // ===== viewfinder =====
            Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.TopCenter) {
                val vf = if (engine.ratio == Ratio.FULL) Modifier.fillMaxSize()
                else Modifier.aspectRatio(engine.ratio.w.toFloat() / engine.ratio.h.toFloat())
                Box(vf.clip(RoundedCornerShape(20.dp)).background(Color(0xFF111111))) {
                    AndroidView(
                        factory = { engine.previewView },
                        modifier = Modifier.fillMaxSize().graphicsLayer {
                            val s = if (engine.softwareStabActive) 1.06f else 1f
                            scaleX = s; scaleY = s
                            translationX = if (engine.softwareStabActive) gyro.offX else 0f
                            translationY = if (engine.softwareStabActive) gyro.offY else 0f
                            if (engine.facing == CameraSelector.LENS_FACING_FRONT && !engine.mirrorFront) scaleX = -s
                        }
                    )
                    Box(
                        Modifier.fillMaxSize()
                            .pointerInput(Unit) { detectTapGestures { o -> focusPt = o; engine.focus(o.x, o.y) } }
                            .pointerInput(Unit) { detectTransformGestures { _, _, z, _ -> if (z != 1f) engine.pinch(z) } }
                    )
                    if (engine.grid) GridOverlay()
                    focusPt?.let { p ->
                        Box(
                            Modifier.offset { IntOffset((p.x - 36.dp.toPx()).roundToInt(), (p.y - 36.dp.toPx()).roundToInt()) }
                                .size(72.dp).border(1.5.dp, Yellow, RoundedCornerShape(4.dp))
                        )
                    }
                    if (engine.countdown > 0)
                        Text("${engine.countdown}", color = Color.White, fontSize = 96.sp,
                            fontWeight = FontWeight.Light, modifier = Modifier.align(Alignment.Center))
                    if (engine.recordingNow)
                        Text("● REC", color = Color.Red, fontWeight = FontWeight.Bold,
                            modifier = Modifier.align(Alignment.TopCenter).padding(10.dp).glass(CircleShape)
                                .padding(horizontal = 12.dp, vertical = 4.dp))

                    // tombol ukuran (seperti iPhone)
                    Box(Modifier.align(Alignment.TopEnd).padding(10.dp)) {
                        GlassPill(text = engine.ratio.label, active = false) {
                            engine.ratio = Ratio.values()[(engine.ratio.ordinal + 1) % Ratio.values().size]
                            engine.bind()
                        }
                    }
                    ZoomChips(engine, Modifier.align(Alignment.BottomCenter).padding(bottom = 14.dp))
                }
            }

            // ===== mode =====
            Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), horizontalArrangement = Arrangement.Center) {
                listOf(Mode.CINEMATIC to "SINEMATIK", Mode.VIDEO to "VIDEO", Mode.PHOTO to "FOTO").forEach { (m, label) ->
                    Text(
                        label,
                        color = if (engine.mode == m) Yellow else Color.White.copy(0.85f),
                        fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.clickable { engine.selectMode(m) }.padding(horizontal = 14.dp, vertical = 8.dp)
                    )
                }
            }

            // ===== kontrol bawah =====
            Row(
                Modifier.fillMaxWidth().padding(start = 28.dp, end = 28.dp, bottom = 14.dp, top = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Thumb(engine.lastUri) { showGallery = true }
                Shutter(engine) { scope.launch { engine.shutter() } }
                Box(
                    Modifier.size(52.dp).glass(CircleShape).clickable { engine.flip() },
                    contentAlignment = Alignment.Center
                ) { Text("⟲", color = Color.White, fontSize = 24.sp) }
            }
        }

        if (engine.screenFlash) Box(Modifier.fillMaxSize().background(Color.White))

        if (showSettings) SettingsSheet(engine, Modifier.align(Alignment.BottomCenter)) {
            engine.save(); showSettings = false
        }
        if (showGallery) GalleryScreen { showGallery = false }
    }
}

@Composable
private fun GlassPill(text: String, active: Boolean, onClick: () -> Unit) {
    Text(
        text,
        color = if (active) Yellow else Color.White,
        fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
        modifier = Modifier.glass(RoundedCornerShape(50)).clickable { onClick() }
            .padding(horizontal = 12.dp, vertical = 8.dp)
    )
}

private data class Chip(val label: String, val z: Float, val camId: String?, val key: Float)

@Composable
private fun ZoomChips(engine: CameraEngine, modifier: Modifier) {
    val scope = rememberCoroutineScope()
    val chips = buildList {
        if (engine.defMinZ < 0.95f) add(Chip(fmt(engine.defMinZ), engine.defMinZ, null, engine.defMinZ))
        add(Chip("1×", 1f, null, 1f))
        val t = engine.teleRatio
        if (t != null && engine.defMaxZ >= t) add(Chip(fmt(t) + "×", t, null, t))
        else if (engine.defMaxZ >= 2f) add(Chip("2×", 2f, null, 2f))
        val front = engine.facing == CameraSelector.LENS_FACING_FRONT
        engine.customLenses.filter { it.front == front }.forEach { l ->
            val n = l.label.toFloatOrNull()
            add(Chip(if (n != null) "${l.label}×" else l.label, 1f, l.id, n ?: 1f))
        }
    }.sortedBy { it.key }

    val selected: Chip? = if (engine.activeCamId != null) chips.firstOrNull { it.camId == engine.activeCamId }
    else chips.filter { it.camId == null }.minByOrNull { abs(it.z - engine.zoom) }

    Row(
        modifier.glass(RoundedCornerShape(50)).padding(horizontal = 6.dp, vertical = 5.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically
    ) {
        chips.forEach { c ->
            val sel = c == selected
            val size by animateFloatAsState(if (sel) 40f else 32f, label = "chip")
            Box(
                Modifier.size(size.dp).clip(CircleShape)
                    .background(if (sel) Color.Black.copy(0.55f) else Color.Transparent)
                    .clickable {
                        scope.launch {
                            if (c.camId != null) {
                                if (engine.activeCamId != c.camId) engine.useCamera(c.camId)
                            } else {
                                if (engine.activeCamId != null) { engine.useCamera(null); delay(400) }
                                engine.smoothZoomTo(c.z)
                            }
                        }
                    },
                contentAlignment = Alignment.Center
            ) {
                Text(
                    if (sel && c.camId == null && abs(c.z - engine.zoom) > 0.05f) fmt(engine.zoom) + "×" else c.label,
                    color = if (sel) Yellow else Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold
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
    val video = engine.mode == Mode.VIDEO
    Box(Modifier.size(80.dp).border(4.dp, Color.White, CircleShape).clickable { onClick() },
        contentAlignment = Alignment.Center) {
        val inner = if (engine.recordingNow) 30.dp else 64.dp
        Box(
            Modifier.size(inner)
                .clip(if (engine.recordingNow) RoundedCornerShape(8.dp) else CircleShape)
                .background(if (video || engine.recordingNow) Color(0xFFFF3B30) else Color.White)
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
        Modifier.size(52.dp).clip(RoundedCornerShape(12.dp)).background(Color(0xFF2A2A2A))
            .border(1.dp, Color.White.copy(0.4f), RoundedCornerShape(12.dp))
            .clickable { onClick() }
    ) {
        bmp?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxSize()) }
    }
}

@Composable
private fun GridOverlay() {
    Canvas(Modifier.fillMaxSize()) {
        val c = Color.White.copy(0.45f)
        for (i in 1..2) {
            drawLine(c, Offset(size.width * i / 3, 0f), Offset(size.width * i / 3, size.height), 1.5f)
            drawLine(c, Offset(0f, size.height * i / 3), Offset(size.width, size.height * i / 3), 1.5f)
        }
    }
}

// ================= SETELAN =================

@Composable
private fun SettingsSheet(engine: CameraEngine, modifier: Modifier, onClose: () -> Unit) {
    Column(
        modifier.fillMaxWidth().imePadding().padding(12.dp).navigationBarsPadding()
            .clip(RoundedCornerShape(28.dp)).background(Color(0xE61C1C1E))
            .glass(RoundedCornerShape(28.dp)).padding(18.dp)
    ) {
        Row(Modifier.fillMaxWidth().padding(bottom = 10.dp), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("Setelan uiCam", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 17.sp)
            Text("Selesai", color = Yellow, modifier = Modifier.clickable { onClose() })
        }
        Column(
            Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            ToggleRow("Grid", engine.grid) { engine.grid = it }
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
            ChoiceRow("Kecepatan kedip flash", listOf("Pelan", "Sedang", "Cepat")[engine.flashSpeed]) {
                engine.flashSpeed = (engine.flashSpeed + 1) % 3
            }

            SectionTitle("Stabilizer")
            ToggleRow(engine.stabLabel, engine.stabOn) { engine.stabOn = it; engine.bind() }
            ChoiceRow("Mode stabilizer", engine.stabMode.label) {
                engine.stabMode = StabMode.values()[(engine.stabMode.ordinal + 1) % StabMode.values().size]
                engine.bind()
            }
            Text(
                "Didukung HP: OIS ${if (engine.hasOis) "ya" else "tidak"} · mode EIS: " +
                    engine.stabModes.joinToString(",").ifEmpty { "-" },
                color = Color.White.copy(0.6f), fontSize = 12.sp
            )
            Text("Aktif di kamera: ${engine.stabDiag}", color = Color.White.copy(0.6f), fontSize = 12.sp)
            Text(
                "EIS video terlihat saat merekam. \"EIS preview\" (Android 13+) menstabilkan tampilan kamera. " +
                    "Nilai EIS=2 berarti preview stabilization aktif.",
                color = Color.White.copy(0.4f), fontSize = 11.sp
            )

            SectionTitle("Lensa tambahan (Camera ID)")
            LensManager(engine)

            Text(
                "Bokeh sinematik: " + if (engine.bokehAvailable) "didukung" else "tidak didukung HP ini",
                color = Color.White.copy(0.6f), fontSize = 12.sp
            )
            Text("uiCam beta v0.1.1", color = Color.White.copy(0.4f), fontSize = 12.sp)
        }
    }
}

@Composable
private fun SectionTitle(t: String) {
    Text(t, color = Yellow, fontWeight = FontWeight.Bold, fontSize = 13.sp, modifier = Modifier.padding(top = 6.dp))
}

@Composable
private fun LensManager(engine: CameraEngine) {
    val rows = remember { engine.cameraRows() }
    var idIn by remember { mutableStateOf("") }
    var labIn by remember { mutableStateOf("") }

    Text(
        "Daftar kamera yang dibuka sistem Android. Ketuk \"+ Tambah\" untuk membuat tombol lensa baru, " +
            "atau isi ID dan label sendiri.",
        color = Color.White.copy(0.5f), fontSize = 11.sp
    )
    rows.forEach { r ->
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text(
                "ID ${r.id} · ${if (r.back) "belakang" else "depan"}" +
                    (r.mm?.let { " · ~${it}mm" } ?: "") +
                    (if (r.physical.isNotEmpty()) " · fisik: ${r.physical}" else ""),
                color = Color.White, fontSize = 12.sp, modifier = Modifier.weight(1f)
            )
            Text("+ Tambah", color = Yellow, fontSize = 12.sp, modifier = Modifier.clickable {
                val mm = r.mm
                val label = when {
                    mm == null -> r.id
                    mm < 18 -> "0.5"
                    mm < 23 -> "0.6"
                    mm < 30 -> "1"
                    else -> "${(mm / 24f).roundToInt()}"
                }
                engine.addLens(label, r.id, !r.back)
            }.padding(8.dp))
        }
    }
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
            Text(
                "${l.label} → ID ${l.id} (${if (l.front) "depan" else "belakang"})",
                color = Color.White, fontSize = 13.sp
            )
            Text("Hapus", color = Color(0xFFFF453A), fontSize = 13.sp, modifier = Modifier.clickable { engine.removeLens(l) })
        }
    }
}

@Composable
private fun Field(hint: String, value: String, w: Dp, onChange: (String) -> Unit) {
    Box(Modifier.width(w).glass(RoundedCornerShape(10.dp)).padding(horizontal = 10.dp, vertical = 8.dp)) {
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
