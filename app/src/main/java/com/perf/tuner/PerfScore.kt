package com.perf.tuner

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Environment
import android.os.StatFs
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong

private fun hueColor(h: Float, off: Float = 0f) = Color.hsv((h + off) % 360f, 0.8f, 1f)
private fun f1(v: Double) = String.format(Locale.US, "%.1f", v)
private fun f2(v: Double) = String.format(Locale.US, "%.2f", v)
private fun ghz(khz: Int) = if (khz <= 0) "--" else String.format(Locale.US, "%.2fGHz", khz / 1_000_000.0)

/**
 * اختبار إجهاد حقيقي للمعالج (مثل CPU Throttling Test):
 * خيط عمل لكل نواة يحسب عمليات صحيحة متتابعة، وكل ثانية نقيس المعدل ونقارنه بأعلى معدل سُجّل.
 * النسبة المنخفضة مع الوقت = المعالج يخنق نفسه بسبب الحرارة.
 * وحدة GIPS تقديرية (عمليات الحلقة × 6 تعليمات)، وليست عدّاد تعليمات عتادياً.
 */
object PerfLab {
    var running by mutableStateOf(false)
    var elapsedMs by mutableLongStateOf(0L)
    var curve by mutableStateOf<List<Float>>(emptyList())
    var gips by mutableStateOf(0.0)
    var freqs by mutableStateOf<List<Int>>(emptyList())
    var hist by mutableStateOf<List<List<Int>>>(emptyList())
    var maxClockKhz by mutableIntStateOf(0)
    var note by mutableStateOf("")
    var lastPct by mutableStateOf<Float?>(null)
    var lastGips by mutableStateOf(0.0)
    var lastDurMs by mutableLongStateOf(0L)
    var score by mutableIntStateOf(0)
    var parts by mutableStateOf<List<Pair<String, Int?>>>(emptyList())

    var floatMode by mutableStateOf(false)      // INT أو FLOAT
    var threadMode by mutableIntStateOf(0)      // 0 = كل الأنوية، 1 = النصف، 2 = نواة واحدة
    @Volatile private var go = false
    @Volatile private var sinkD = 0.0
    @Volatile var startNs = 0L
    @Volatile private var sink = 0L
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var loaded = false

    fun init(ctx: Context) {
        if (loaded) return
        loaded = true
        val sp = ctx.applicationContext.getSharedPreferences("perflab", 0)
        val p = sp.getFloat("pct", -1f)
        lastPct = if (p >= 0f) p else null
        lastGips = sp.getFloat("gips", 0f).toDouble()
        lastDurMs = sp.getLong("dur", 0L)
        refresh(ctx)
    }

    fun stop() { go = false; running = false }

    private fun batteryIntent(ctx: Context): Intent? = ctx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
    fun batteryTempC(ctx: Context): Float = (batteryIntent(ctx)?.getIntExtra("temperature", 0) ?: 0) / 10f

    /** الدرجة من 100: المعالج 50% + الذاكرة 20% + الحرارة 15% + التخزين 15%؛ ما لا يتوفر يُستبعد */
    fun refresh(ctx: Context) {
        val app = ctx.applicationContext
        val mi = ActivityManager.MemoryInfo()
        (app.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).getMemoryInfo(mi)
        val ram = (mi.availMem.toDouble() / mi.totalMem * 200).coerceIn(0.0, 100.0).toInt()
        val temp = batteryTempC(app)
        val th = if (temp <= 0f) null else ((45.0 - temp) / 15.0 * 100).coerceIn(0.0, 100.0).toInt()
        val sf = StatFs(Environment.getDataDirectory().path)
        val st = (sf.availableBytes.toDouble() / sf.totalBytes / 0.3 * 100).coerceIn(0.0, 100.0).toInt()
        val cpu = if (running && curve.isNotEmpty()) curve.last().toInt() else lastPct?.toInt()
        val comps = listOf(Triple("CPU", cpu, 50), Triple("RAM", ram, 20), Triple("حرارة", th, 15), Triple("تخزين", st, 15))
        val used = comps.filter { it.second != null }
        val w = used.sumOf { it.third }
        score = if (w == 0) 0 else (used.sumOf { it.second!! * it.third } / w.toDouble()).toInt().coerceIn(0, 100)
        parts = comps.map { it.first to it.second }
    }

    private fun canReadFiles(): Boolean = try {
        File("/sys/devices/system/cpu/cpu0/cpufreq/scaling_cur_freq").readText().trim().toIntOrNull() != null
    } catch (e: Throwable) { false }

    private fun readFreqs(n: Int, files: Boolean): List<Int> {
        if (files) return (0 until n).map { i ->
            try { File("/sys/devices/system/cpu/cpu$i/cpufreq/scaling_cur_freq").readText().trim().toIntOrNull() ?: 0 } catch (e: Throwable) { 0 }
        }
        val sb = StringBuilder()
        for (i in 0 until n) sb.append("echo $i:\$(cat /sys/devices/system/cpu/cpu$i/cpufreq/scaling_cur_freq 2>/dev/null)\n")
        val map = Shell.run(sb.toString()).second.lines().mapNotNull { l ->
            val p = l.split(':')
            if (p.size == 2) p[0].trim().toIntOrNull()?.let { it to (p[1].trim().toIntOrNull() ?: 0) } else null
        }.toMap()
        return (0 until n).map { map[it] ?: 0 }
    }

    fun start(ctx: Context) {
        if (running) return
        val app = ctx.applicationContext
        val n = Runtime.getRuntime().availableProcessors()
        running = true; go = true; note = ""
        curve = emptyList(); gips = 0.0; elapsedMs = 0L; maxClockKhz = 0
        hist = List(n) { emptyList() }; freqs = List(n) { 0 }
        startNs = System.nanoTime()
        val counter = AtomicLong(0)
        val nw = when (threadMode) { 0 -> n; 1 -> maxOf(1, n / 2); else -> 1 }
        val fl = floatMode
        val threads = List(nw) { idx ->
            Thread {
                var x = idx.toLong() + 12345L
                var f = 1.0 + idx
                while (go) {
                    var i = 0
                    if (fl) {
                        while (i < 20000) { f = f * 1.0000001 + 0.0000001; f = f - f * 0.0000001; i++ }
                        sinkD = f
                    } else {
                        while (i < 20000) { x = x * 6364136223846793005L + 1442695040888963407L; x = x xor (x ushr 13); i++ }
                        sink = x
                    }
                    counter.addAndGet(20000)
                }
            }.apply { isDaemon = true; priority = Thread.MAX_PRIORITY }
        }
        threads.forEach { it.start() }
        scope.launch {
            var lastC = 0L; var lastNs = startNs; var peak = 0.0; var peakGips = 0.0
            val files = canReadFiles()
            try {
                while (go) {
                    delay(1000)
                    if (!go) break
                    val now = System.nanoTime(); val c = counter.get()
                    val rate = (c - lastC) / ((now - lastNs) / 1e9)
                    lastC = c; lastNs = now
                    elapsedMs = (now - startNs) / 1_000_000
                    if (rate > peak) peak = rate
                    curve = curve + (if (peak > 0) (rate / peak * 100).toFloat().coerceIn(0f, 100f) else 100f)
                    gips = rate * 6 / 1e9
                    if (gips > peakGips) peakGips = gips
                    val f = readFreqs(n, files)
                    freqs = f
                    hist = hist.mapIndexed { i, l -> (l + f.getOrElse(i) { 0 }).takeLast(30) }
                    maxClockKhz = maxOf(maxClockKhz, f.maxOrNull() ?: 0)
                    refresh(app)
                    val b = batteryIntent(app)
                    val temp = (b?.getIntExtra("temperature", 0) ?: 0) / 10f
                    val level = b?.getIntExtra("level", 100) ?: 100
                    val plugged = (b?.getIntExtra("plugged", 0) ?: 0) != 0
                    if (temp >= 45f) { note = "⛔ توقف الاختبار تلقائياً: حرارة البطارية ${f1(temp.toDouble())}°م"; break }
                    if (level < 15 && !plugged) { note = "⛔ توقف الاختبار: البطارية أقل من 15%"; break }
                }
            } finally {
                go = false; running = false
                val tail = curve.takeLast(10)
                if (tail.isNotEmpty()) {
                    lastPct = tail.average().toFloat(); lastGips = peakGips; lastDurMs = elapsedMs
                    app.getSharedPreferences("perflab", 0).edit()
                        .putFloat("pct", lastPct!!).putFloat("gips", peakGips.toFloat()).putLong("dur", elapsedMs).apply()
                }
                refresh(app)
            }
        }
    }
}

// ───────────── العلامة الجانبية المتدلّية ─────────────
@Composable
fun PerfScoreTab(modifier: Modifier, onOpen: () -> Unit) {
    val ctx = LocalContext.current
    val hue = LocalHue.current
    LaunchedEffect(Unit) {
        PerfLab.init(ctx)
        while (true) { withContext(Dispatchers.Default) { PerfLab.refresh(ctx) }; delay(5000) }
    }
    val t = rememberInfiniteTransition(label = "scoreTab")
    val sway = t.animateFloat(-6f, 6f, infiniteRepeatable(tween(2400, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "sway")
    val bob = t.animateFloat(-16f, 16f, infiniteRepeatable(tween(5200, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "bob")
    val pulse = t.animateFloat(0.3f, 1f, infiniteRepeatable(tween(1300, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "pulse")
    var dragY by remember { mutableFloatStateOf(0f) }
    Box(
        modifier
            .offset { IntOffset(0, (dragY + bob.value.dp.toPx()).toInt()) }
            .graphicsLayer { rotationZ = sway.value; transformOrigin = TransformOrigin(1f, 0f) }
            .width(40.dp).height(190.dp)
            .drawBehind {
                val h = hue.value
                val r = CornerRadius(20.dp.toPx())
                val brush = Brush.linearGradient(listOf(hueColor(h), hueColor(h, 120f), hueColor(h, 240f)))
                for (i in 4 downTo 1) drawRoundRect(brush, cornerRadius = r, style = Stroke((i * 4).dp.toPx()), alpha = 0.05f + 0.06f * pulse.value)
                drawRoundRect(Brush.verticalGradient(listOf(Color(0xFF2A2350).copy(alpha = .85f), Color(0xFF14102B).copy(alpha = .75f))), cornerRadius = r)
                drawRoundRect(brush, cornerRadius = r, style = Stroke(2.dp.toPx()))
            }
            .pointerInput(Unit) { detectTapGestures { onOpen() } }
            .pointerInput(Unit) { detectVerticalDragGestures { _, d -> dragY += d } },
        contentAlignment = Alignment.Center
    ) {
        Text(
            "PERFORMANCE SCORE",
            Modifier.requiredWidth(130.dp).rotate(90f).padding(top = 0.dp),
            textAlign = TextAlign.Center, maxLines = 1, softWrap = false, fontSize = 10.sp, color = Color.White, fontWeight = FontWeight.Black,
            style = TextStyle(shadow = Shadow(Color(0xFF00E5FF), blurRadius = 14f), letterSpacing = 1.sp)
        )
        Text("${PerfLab.score}", Modifier.align(Alignment.TopCenter).padding(top = 8.dp), color = Color(0xFF7CFFB2), fontSize = 15.sp, fontWeight = FontWeight.Black)
    }
}

// ───────────── لوحة performance score ─────────────
@Composable
fun PerfScorePanel(onClose: () -> Unit) {
    val ctx = LocalContext.current
    val hue = LocalHue.current
    val view = LocalView.current
    LaunchedEffect(Unit) {
        PerfLab.init(ctx)
        while (true) { withContext(Dispatchers.Default) { PerfLab.refresh(ctx) }; delay(2000) }
    }
    LaunchedEffect(PerfLab.running) { view.keepScreenOn = PerfLab.running }
    DisposableEffect(Unit) { onDispose { PerfLab.stop(); view.keepScreenOn = false } }
    val timerMs by produceState(PerfLab.elapsedMs, PerfLab.running) {
        if (PerfLab.running) {
            while (PerfLab.running) { value = (System.nanoTime() - PerfLab.startNs) / 1_000_000; delay(100) }
        } else value = PerfLab.elapsedMs
    }
    Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color(0xF00B0B18), Color(0xF016122E))))) {
        Column(
            Modifier.fillMaxSize().statusBarsPadding().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("⚡ PERFORMANCE SCORE", Modifier.weight(1f), color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Black,
                    style = TextStyle(shadow = Shadow(Color(0xFF00E5FF), blurRadius = 16f)))
                TextButton(onClick = onClose) { Text("✕", fontSize = 20.sp, color = Color.White) }
            }
            ScoreBar(hue)

            // التحكم + المؤقت
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                GlassButton(if (PerfLab.running) "STOP TEST" else "START TEST", Modifier.weight(1f)) {
                    if (PerfLab.running) PerfLab.stop() else PerfLab.start(ctx)
                }
                val s = timerMs / 1000
                Text(String.format(Locale.US, "%02d:%02d:%d", s / 60, s % 60, (timerMs % 1000) / 100),
                    color = Color(0xFFB8B3D9), fontSize = 22.sp, fontWeight = FontWeight.Bold)
            }
            if (PerfLab.note.isNotEmpty()) Text(PerfLab.note, color = Color(0xFFFFB4AB), fontSize = 12.sp)

            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                GlassButton("TEST: " + if (PerfLab.floatMode) "FLOAT" else "INT", Modifier.weight(1f), !PerfLab.running) { PerfLab.floatMode = !PerfLab.floatMode }
                GlassButton("CORES: " + listOf("ALL", "HALF", "1")[PerfLab.threadMode], Modifier.weight(1f), !PerfLab.running) { PerfLab.threadMode = (PerfLab.threadMode + 1) % 3 }
            }

            GraphCard(hue)
            CpuCard(hue)

            Text(
                "اختبار إجهاد يشغّل كل أنوية المعالج بأقصى طاقتها: يسخّن الهاتف ويستهلك البطارية. يتوقف تلقائياً عند 45°م أو بطارية أقل من 15%، " +
                    "ويتوقف أيضاً إذا أغلقت هذه اللوحة. النسبة المنخفضة مع الوقت تعني أن المعالج يخفّض سرعته بسبب الحرارة (throttling).",
                color = Color(0xFF8E89B0), fontSize = 11.sp
            )
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun ScoreBar(hue: State<Float>) {
    val s = PerfLab.score
    Column(Modifier.fillMaxWidth().glass(20.dp, hue).padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("performance score", Modifier.weight(1f), color = Color.White, fontWeight = FontWeight.Bold, fontSize = 15.sp)
            Text("$s/100", color = Color.White, fontWeight = FontWeight.Black, fontSize = 22.sp,
                style = TextStyle(shadow = Shadow(Color(0xFF00E5FF), blurRadius = 14f)))
        }
        Box(
            Modifier.fillMaxWidth().height(18.dp).clip(RoundedCornerShape(9.dp)).background(Color.White.copy(alpha = .12f))
                .drawBehind {
                    val h = hue.value
                    val brush = Brush.horizontalGradient(listOf(hueColor(h), hueColor(h, 90f), hueColor(h, 180f), hueColor(h, 270f)))
                    val w = size.width * s / 100f
                    drawRoundRect(brush, size = Size(w, size.height), cornerRadius = CornerRadius(9.dp.toPx()), alpha = .35f)
                    drawRoundRect(brush, size = Size(w, size.height * .55f), cornerRadius = CornerRadius(9.dp.toPx()))
                }
        )
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            PerfLab.parts.forEach { (n, v) ->
                Column(Modifier.weight(1f).glass(10.dp).padding(6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(n, color = Color(0xFFB8B3D9), fontSize = 10.sp)
                    Text(if (v == null) "--" else "$v", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                }
            }
        }
        Text("تقدير تقريبي من 100: المعالج 50% + الذاكرة 20% + الحرارة 15% + التخزين 15%. المعالج «--» حتى تُجري الاختبار مرة.",
            color = Color(0xFF8E89B0), fontSize = 10.sp)
    }
}

@Composable
private fun GraphCard(hue: State<Float>) {
    Column(Modifier.fillMaxWidth().glass(16.dp, hue).padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("performance over time graph", Modifier.fillMaxWidth(), textAlign = TextAlign.Center, color = Color(0xFFB8B3D9), fontWeight = FontWeight.Bold, fontSize = 12.sp)
        Row {
            Column(Modifier.height(180.dp).padding(end = 4.dp), verticalArrangement = Arrangement.SpaceBetween) {
                listOf("100%", "80%", "60%", "40%", "20%", "0").forEach { Text(it, fontSize = 9.sp, color = Color(0xFF8E89B0)) }
            }
            Canvas(Modifier.weight(1f).height(180.dp).clip(RoundedCornerShape(8.dp)).background(Color.White.copy(alpha = .06f))) {
                val pts = PerfLab.curve
                val w = size.width; val h = size.height
                for (i in 0..5) drawLine(Color.White.copy(alpha = .14f), Offset(0f, h * i / 5f), Offset(w, h * i / 5f), 1.dp.toPx())
                val range = maxOf(120, pts.size).toFloat()
                val step = if (range <= 180f) 10 else 60
                var sec = step
                while (sec < range) {
                    val x = w * sec / range
                    drawLine(Color.White.copy(alpha = .10f), Offset(x, 0f), Offset(x, h), 1.dp.toPx()); sec += step
                }
                if (pts.size > 1) {
                    val stride = maxOf(1, pts.size / 600)
                    val line = Path(); val fill = Path()
                    var first = true; var lastX = 0f
                    pts.forEachIndexed { i, p ->
                        if (i % stride == 0 || i == pts.lastIndex) {
                            val x = w * i / range; val y = h * (1f - p / 100f)
                            if (first) { line.moveTo(x, y); fill.moveTo(x, h); fill.lineTo(x, y); first = false }
                            else { line.lineTo(x, y); fill.lineTo(x, y) }
                            lastX = x
                        }
                    }
                    fill.lineTo(lastX, h); fill.close()
                    drawPath(fill, Brush.verticalGradient(listOf(Color(0xFFFFEE58), Color(0xFF00E676)), startY = 0f, endY = h), alpha = .65f)
                    drawPath(line, Color.White, style = Stroke(2.dp.toPx()))
                }
            }
        }
        Text("time (interval 10s)", Modifier.fillMaxWidth(), textAlign = TextAlign.End, fontSize = 9.sp, color = Color(0xFF8E89B0))
        Text("Performance: ${f2(PerfLab.gips)} GIPS", Modifier.fillMaxWidth(), textAlign = TextAlign.Center, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 16.sp)
        PerfLab.lastPct?.let {
            Text("آخر اختبار: متوسط الأداء المستدام ${it.toInt()}% • أقصى ${f2(PerfLab.lastGips)} GIPS • ${PerfLab.lastDurMs / 1000} ث",
                Modifier.fillMaxWidth(), textAlign = TextAlign.Center, color = Color(0xFF9FD3FF), fontSize = 11.sp)
        }
        Text("GIPS هنا تقدير نسبي لمقارنة هاتفك بنفسه قبل/بعد التحسين، وليس عدّاد تعليمات حقيقياً.",
            Modifier.fillMaxWidth(), textAlign = TextAlign.Center, color = Color(0xFF8E89B0), fontSize = 10.sp)
    }
}

@Composable
private fun CpuCard(hue: State<Float>) {
    val n = PerfLab.freqs.size.takeIf { it > 0 } ?: Runtime.getRuntime().availableProcessors()
    Column(Modifier.fillMaxWidth().glass(16.dp, hue).padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("CPU Monitor", Modifier.fillMaxWidth(), textAlign = TextAlign.Center, color = Color(0xFFB8B3D9), fontWeight = FontWeight.Bold, fontSize = 12.sp)
        (0 until n).chunked(4).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                row.forEach { i ->
                    Column(Modifier.weight(1f).glass(10.dp).padding(6.dp)) {
                        Text(ghz(PerfLab.freqs.getOrNull(i) ?: 0), color = Color(0xFF30D158), fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        Canvas(Modifier.fillMaxWidth().height(46.dp)) {
                            val hs = PerfLab.hist.getOrNull(i).orEmpty()
                            val mx = (PerfLab.maxClockKhz.takeIf { it > 0 } ?: 1).toFloat()
                            for (g in 1..3) drawLine(Color.White.copy(alpha = .12f), Offset(0f, size.height * g / 4f), Offset(size.width, size.height * g / 4f), 1f)
                            if (hs.size > 1) {
                                val p = Path()
                                hs.forEachIndexed { k, f ->
                                    val x = size.width - (hs.size - 1 - k) * size.width / 29f
                                    val y = size.height * (1f - (f / mx).coerceIn(0f, 1f))
                                    if (k == 0) p.moveTo(x, y) else p.lineTo(x, y)
                                }
                                drawPath(p, Color(0xFF30D158), style = Stroke(2.dp.toPx()))
                            }
                        }
                    }
                }
                repeat(4 - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
        Text("MAX CPU CLOCK: ${ghz(PerfLab.maxClockKhz)}", color = Color(0xFF30D158), fontSize = 12.sp, fontWeight = FontWeight.Bold)
    }
}
