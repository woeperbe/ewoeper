package be.woeper.eclock

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.tan

// The screens of the eSensor32 and the eSensorDual32: their red 7-segment displays as on their own main page,
// the readings, the 24 hour chart (smooth curves, like the clock's) and the minimum / maximum.

// ---- 7-segment display

private val SEG_ON = Color(0xFFFF3B1F)
private val SEG_OFF = Color(0xFF2B0F0C)
private val SEG_GLOW = Color(0x59FF3B1F)
private val SEG_PANEL = Color(0xFF0D0A0A)
private val SEG_EDGE = Color(0xFF2B2323)

// the segments of the web page's SVG, in a 56 x 100 digit
private fun pts(vararg v: Float): List<Offset> = List(v.size / 2) { Offset(v[2 * it], v[2 * it + 1]) }
private val SEGS: List<List<Offset>> = listOf(
    pts(10f, 6f, 15f, 1f, 41f, 1f, 46f, 6f, 41f, 11f, 15f, 11f),         // a
    pts(50f, 10f, 55f, 15f, 55f, 43f, 50f, 48f, 45f, 43f, 45f, 15f),     // b
    pts(50f, 52f, 55f, 57f, 55f, 85f, 50f, 90f, 45f, 85f, 45f, 57f),     // c
    pts(10f, 94f, 15f, 89f, 41f, 89f, 46f, 94f, 41f, 99f, 15f, 99f),     // d
    pts(6f, 52f, 11f, 57f, 11f, 85f, 6f, 90f, 1f, 85f, 1f, 57f),         // e
    pts(6f, 10f, 11f, 15f, 11f, 43f, 6f, 48f, 1f, 43f, 1f, 15f),         // f
    pts(10f, 50f, 15f, 45f, 41f, 45f, 46f, 50f, 41f, 55f, 15f, 55f),     // g
)
private const val PITCH = 66f
private val SLANT = tan(-6.0 * PI / 180.0).toFloat()                     // the digits lean like real ones

/** A row of red 7-segment digits, drawn like the device's web page. Each byte: bit 0..6 = segments a..g, bit 7 = point. */
@Composable
fun SevenSegment(digits: List<Int>, modifier: Modifier = Modifier) {
    val designW = (max(digits.size, 1) - 1) * PITCH + 63f + 12f + 8f
    val designH = 104f
    Canvas(modifier.aspectRatio(designW / designH)) {
        val s = min(size.width / designW, size.height / designH)
        val ox = (size.width - designW * s) / 2f + (4f + 11f) * s         // room for the slant at the bottom left
        val oy = (size.height - designH * s) / 2f + 2f * s
        fun pt(x: Float, y: Float) = Offset(ox + (x + SLANT * y) * s, oy + y * s)
        val lit = Path(); val dark = Path()
        for ((i, m) in digits.withIndex()) {
            val dx = i * PITCH
            for (k in 0 until 7) {
                val p = Path()
                SEGS[k].forEachIndexed { idx, o -> val q = pt(o.x + dx, o.y); if (idx == 0) p.moveTo(q.x, q.y) else p.lineTo(q.x, q.y) }
                p.close()
                if (((m shr k) and 1) == 1) lit.addPath(p) else dark.addPath(p)
            }
            val dot = Path().apply { addOval(Rect(center = pt(60f + dx, 94f), radius = 4.8f * s)) }
            if ((m and 0x80) != 0) lit.addPath(dot) else dark.addPath(dot)
        }
        drawPath(dark, SEG_OFF)
        drawPath(lit, SEG_GLOW, style = Stroke(5f * s, join = StrokeJoin.Round))    // the glow
        drawPath(lit, SEG_ON)
    }
}

/** A 7-segment display in its dark case. */
@Composable
fun SegmentPanel(digits: List<Int>, modifier: Modifier = Modifier) {
    Box(
        modifier.clip(RoundedCornerShape(6.dp)).background(SEG_PANEL)
            .border(BorderStroke(1.dp, SEG_EDGE), RoundedCornerShape(6.dp)).padding(10.dp)
    ) { SevenSegment(digits, Modifier.fillMaxWidth()) }
}

/** The eSensor32's displays, worked out the same way as its web page (and its TM1637 / MAX7219 displays). */
object SensorDigits {
    private val font = intArrayOf(0x3F, 0x06, 0x5B, 0x4F, 0x66, 0x6D, 0x7D, 0x07, 0x7F, 0x6F)
    const val MINUS = 0x40
    const val DEG = 0x63
    const val DEG_NEG = 0x6B
    const val HUM = 0x5C
    private const val DP = 0x80

    /** Top display: the value with one decimal in 3 digits, and a symbol (degree or humidity) in the 4th. */
    fun top(v: Float, symbol: Int): List<Int> {
        val n = Math.round(v * 10f)
        var neg = n < 0
        var a = abs(n)
        val d = intArrayOf(0, 0, 0)
        if (n == 0) d[2] = font[0] else {
            for (i in 2 downTo 0) {
                val g = a % 10
                d[i] = if (g == 0 && a == 0) 0 else font[g]
                if (g == 0 && a == 0 && neg) { d[i] = MINUS; neg = false }
                a /= 10
            }
        }
        if (symbol != HUM) {
            if (v < 0 && v > -1) { d[1] = font[0]; d[0] = MINUS }
            if (v > 0 && v < 1) d[1] = font[0]
        }
        d[1] = d[1] or DP
        return d.toList() + symbol
    }

    /** Lower displays: right aligned in 4 digits, the point on the digit before it. */
    fun half(v: Float): List<Int> {
        val s = "%.1f".us(v)
        val r = ArrayList<Int>()
        var dot = false
        for (c in s.reversed()) {
            if (r.size >= 4) break
            if (c == '.') { dot = true; continue }
            val b = if (c == '-') MINUS else (if (c in '0'..'9') font[c - '0'] else 0)
            r.add(b or (if (dot) DP else 0))
            dot = false
        }
        while (r.size < 4) r.add(0)
        return r.reversed()
    }
}

// ---- Shared pieces

/** Swipe left / right on a display: next / previous device of my list. */
@Composable
fun Modifier.swipeToSwitch(vm: ClockViewModel): Modifier {
    val saved by vm.saved.collectAsState()
    val swipeTo = with(LocalDensity.current) { 40.dp.toPx() }
    return this.pointerInput(saved.size) {
        if (saved.size > 1) {
            var total = 0f
            detectHorizontalDragGestures(
                onDragStart = { total = 0f },
                onDragEnd = { if (abs(total) > swipeTo) vm.switchClock(if (total < 0) 1 else -1) },
                onHorizontalDrag = { change, delta -> change.consume(); total += delta }
            )
        }
    }
}

/** "Minimum 06:12, maximum 14:40" when the device sends times ("Show times" on in its settings). */
@Composable
private fun TimesLine(minAt: String, maxAt: String) {
    val parts = listOfNotNull(if (minAt.isEmpty()) null else "Minimum $minAt", if (maxAt.isEmpty()) null else "maximum $maxAt")
    if (parts.isNotEmpty()) Text(parts.joinToString(",  "), color = pal.soft, fontSize = 13.sp)
}

// ---- eSensor32

@Composable
fun SensorScreen(vm: ClockViewModel) {
    val live by vm.sensorLive.collectAsState()
    val hist by vm.hist.collectAsState()
    val home by vm.home.collectAsState()
    val saved by vm.saved.collectAsState()
    val hasHum = !(hist?.hum?.isEmpty() ?: true) || home?.hasHum == true
    val slot by produceState(System.currentTimeMillis() / 5000L) { while (true) { value = System.currentTimeMillis() / 5000L; delay(1000) } }
    Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        val l = live
        if (l == null) Text("Waiting for the sensor ...", color = pal.soft, fontSize = 13.sp)
        // the three displays: temperature (taking turns with humidity when the sensor does that), minimum, maximum
        val turnHum = (home?.showHum ?: false) && hasHum && slot % 2L == 1L
        val topDigits: List<Int> = when {
            l == null -> listOf(0, 0, 0, 0)
            turnHum && l.h != null -> SensorDigits.top(l.h, SensorDigits.HUM)
            l.t == null -> listOf(0, 0, 0, 0)
            else -> SensorDigits.top(l.t, if (l.t < -10f) SensorDigits.DEG_NEG else SensorDigits.DEG)
        }
        val all = l?.showsAllTime ?: false
        val mn = if (all) l?.amn else l?.mn
        val mx = if (all) l?.amx else l?.mx
        Column(Modifier.fillMaxWidth().swipeToSwitch(vm).padding(vertical = 6.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
            SegmentPanel(topDigits, Modifier.padding(horizontal = 36.dp).widthIn(max = 300.dp).fillMaxWidth())
            Row(Modifier.widthIn(max = 360.dp).padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    SegmentPanel(mn?.let { SensorDigits.half(it) } ?: listOf(0, 0, 0, 0), Modifier.fillMaxWidth())
                    Text(if (all) "Minimum, all time" else "Minimum", color = pal.soft, fontSize = 12.sp)
                }
                Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    SegmentPanel(mx?.let { SensorDigits.half(it) } ?: listOf(0, 0, 0, 0), Modifier.fillMaxWidth())
                    Text(if (all) "Maximum, all time" else "Maximum", color = pal.soft, fontSize = 12.sp)
                }
            }
        }
        if (saved.size > 1) Text("Swipe the display to go to your next device", color = pal.soft, fontSize = 12.sp)
        if (l != null && l.t != null) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text("%.1f".us(l.t) + " °C", fontSize = 34.sp, fontWeight = FontWeight.Bold)
                if (hasHum && l.h != null) Text("%.1f".us(l.h) + " % humidity", color = pal.soft)
            }
        }
        Text("Last 24 hours", fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
        HistChart(hist)
        ChartLegend(showHum = hasHum)
        if (l != null) {
            Column { RangeRow("Today", l.mn, l.mx, l.t); TimesLine(l.mnt, l.mxt) }
            if (l.amn != null && l.amx != null && l.amx > l.amn) Column { RangeRow("All time", l.amn, l.amx, l.t); TimesLine(l.amnt, l.amxt) }
            val parts = listOfNotNull(if (l.now.isEmpty()) null else "Sensor time ${l.now}", if (l.rssi < 0) "Wi-Fi ${l.rssi} dBm" else null)
            if (parts.isNotEmpty()) Text(parts.joinToString("  ·  "), color = pal.soft, fontSize = 13.sp)
        }
        Box(Modifier.padding(top = 4.dp)) {
        }
    }
}

// ---- eSensorDual32

@Composable
fun DualScreen(vm: ClockViewModel) {
    val live by vm.dualLive.collectAsState()
    val hist by vm.dualHist.collectAsState()
    val home by vm.home.collectAsState()
    val saved by vm.saved.collectAsState()
    val names = home?.names ?: listOf("Sensor 0", "Sensor 1")
    val colors = home?.colors?.takeIf { it.size == 2 }?.map { parseHex(it) } ?: listOf(pal.temp, pal.hum)
    fun segs(i: Int): List<Int> = live?.seg?.getOrNull(i)?.takeIf { it.isNotEmpty() } ?: listOf(0, 0, 0, 0)   // before the first answer: dark digits
    Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        if (live == null) Text("Waiting for the device ...", color = pal.soft, fontSize = 13.sp)
        Row(Modifier.fillMaxWidth().swipeToSwitch(vm), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.Top) {
            for (i in 0..1) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    SegmentPanel(segs(i), Modifier.fillMaxWidth())
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(9.dp).clip(CircleShape).background(colors[i]))
                        Text(names[i], fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
        if (saved.size > 1) Text("Swipe the displays to go to your next device", color = pal.soft, fontSize = 12.sp)
        Text("Last 24 hours", fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
        DualChart(hist, colors)
        Row(horizontalArrangement = Arrangement.spacedBy(18.dp), verticalAlignment = Alignment.CenterVertically) {
            for (i in 0..1) Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(26.dp, 3.dp).clip(CircleShape).background(colors[i]))
                Text(names[i], color = pal.soft, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        live?.let { l ->
            for (i in 0..1) Column {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Box(Modifier.size(9.dp).clip(CircleShape).background(colors[i]))
                    Text(names[i], fontSize = 16.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                    l.now[i]?.let { Text("%.1f".us(it) + " °C", fontSize = 16.sp, fontWeight = FontWeight.Bold) }
                }
                RangeRow("", l.min[i], l.max[i], l.now[i])
                TimesLine(l.minAt[i], l.maxAt[i])
            }
            if (l.time.isNotEmpty()) Text("Device time ${l.time}", color = pal.soft, fontSize = 13.sp)
        }
        Box(Modifier.padding(top = 4.dp)) {
        }
    }
}

/** Last 24 hours of both sensors: two smooth temperature curves on one scale. */
@Composable
fun DualChart(hist: DualHist?, colors: List<Color>, modifier: Modifier = Modifier) {
    val c0 = pal
    val textPx = with(LocalDensity.current) { 13.dp.toPx() }
    val paint = android.graphics.Paint().apply { isAntiAlias = true; textSize = textPx; color = c0.soft.toArgb() }
    Canvas(modifier.fillMaxWidth().height(230.dp)) {
        val left = textPx * 2.8f
        val right = size.width - textPx * 1.2f
        val top = textPx * 0.6f
        val bottom = size.height - textPx * 1.9f
        val n = hist?.series?.maxOfOrNull { it.size } ?: 0
        if (hist == null || n < 2) return@Canvas
        val lines = hist.series.map { Smooth.soften(it, 3.0) }
        val all = lines.flatMap { l -> l.filterNotNull() }
        if (all.isEmpty()) return@Canvas
        val ax = Smooth.axis(all.min(), all.max(), 2f)
        fun xAt(i: Int) = left + (right - left) * i / (n - 1)
        fun yAt(v: Float) = bottom - (bottom - top) * (v - ax.min) / (ax.max - ax.min)
        val nc = drawContext.canvas.nativeCanvas
        val thin = 1.dp.toPx()
        for (k in 0..4) {
            val y = bottom - (bottom - top) * k / 4f
            drawLine(c0.grid, Offset(left, y), Offset(right, y), thin)
            paint.textAlign = android.graphics.Paint.Align.RIGHT
            nc.drawText((if (ax.decimals) "%.1f°" else "%.0f°").us(ax.min + (ax.max - ax.min) * k / 4f), left - 6.dp.toPx(), y + textPx / 3f, paint)
        }
        for (i in 0 until n) {
            val s = hist.end - (n - 1 - i).toLong() * hist.step
            if (s % 10800L == 0L) {
                drawLine(c0.grid, Offset(xAt(i), top), Offset(xAt(i), bottom), thin)
                paint.textAlign = android.graphics.Paint.Align.CENTER
                nc.drawText("%02dh".us((s / 3600L) % 24), xAt(i), bottom + textPx * 1.1f + textPx / 3f, paint)
            }
        }
        lines.forEachIndexed { k, line ->
            val col = if (k < colors.size) colors[k] else c0.temp
            val off = n - line.size                           // a shorter list ends at the newest slot
            drawPath(Smooth.curve(line, { xAt(it + off) }, ::yAt), col, style = Stroke(2.6.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
            val last = line.indexOfLast { it != null }
            if (last >= 0) drawCircle(col, 4.5.dp.toPx(), Offset(xAt(last + off), yAt(line[last]!!)))
        }
    }
}
