package be.woeper.eclock

import android.graphics.Paint
import android.graphics.Typeface
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.Month
import java.time.format.TextStyle
import java.util.Locale
import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin


private fun kw(w: Int) = "%.2f".us(w / 1000.0)
private fun monthName(ym: Int, style: TextStyle = TextStyle.SHORT) = Month.of(((ym % 100).coerceIn(1, 12))).getDisplayName(style, Locale.ENGLISH)

/** "2026-12-01 08:45" -> "01/12 08:45" */
private fun shortStamp(at: String): String =
    if (at.length >= 16) "${at.substring(8, 10)}/${at.substring(5, 7)} ${at.substring(11, 16)}" else ""

@Composable
fun PeakScreen(vm: ClockViewModel) {
    val p by vm.peak.collectAsState()
    val peak = p
    Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (peak == null) { Text("Waiting for the month peak ...", color = pal.soft); return@Column }
        if (!peak.ok) Text("The P1 meter is not being read right now.", color = pal.bad)
        val limit = max(peak.monthW, peak.floorW)                       // a quarter hour above this is a new peak
        val scale = max(5.0, ceil(limit / 1000.0 + 1.5))
        val left = (900 - peak.elapsedS).coerceAtLeast(0)
        Gauge(peak, limit, scale, left)
        val room = (limit - peak.avgW).coerceAtLeast(0)                 // W of quarter average still free
        val kwh = room * 0.25 / 1000.0                                   // energy that may still be taken this quarter hour
        val avgLeft = if (left > 0) room * 900.0 / left / 1000.0 else 0.0
        val endMin = ((System.currentTimeMillis() / 1000L) / 900L + 1) * 900L
        val endText = java.text.SimpleDateFormat("HH:mm", Locale.US).format(java.util.Date(endMin * 1000L))
        if (peak.projW <= limit)
            Text("No new peak if you take less than %.2f kWh from the grid until %s (on average %.2f kW)".us(kwh, endText, avgLeft), color = pal.good, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
        else
            Text("Heading for a new peak: %s kW this quarter hour. Switch something off.".us(kw(peak.projW)), color = pal.bad, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
        Line("From the grid now", "${kw(peak.nowW)} kW")
        Line("This quarter so far", "${kw(peak.avgW)} kW")
        val monthLabel = "${monthName(currentYm(peak))} peak"
        Line(monthLabel, "${kw(peak.monthW)} kW", sub = shortStamp(peak.monthAt))
        Line("12-month average", "${kw(peak.avg12W)} kW")
        val euro = peak.bill_euro()
        Line("Billing year since ${monthName(peak.yearStart)} (peak, ${peak.billN} months)", "${kw(peak.billW)} kW  € ${"%.0f".us(euro)}")
        Bars(peak)
        Text(
            "Billing peak: the monthly peaks of the billing year, which starts in ${monthName(peak.yearStart)}, weighted by their days; € ${"%.2f".us(peak.rate)}/kW/year + ${"%.0f".us(peak.vat)}% VAT.",
            color = pal.soft, fontSize = 13.sp
        )
    }
}

private fun Peak.bill_euro(): Double = billW / 1000.0 * rate * (1 + vat / 100.0)

/** Year-month of today, as 202612. */
private fun currentYm(peak: Peak): Int {
    val c = java.util.Calendar.getInstance()
    return c.get(java.util.Calendar.YEAR) * 100 + c.get(java.util.Calendar.MONTH) + 1
}

@Composable
private fun Line(label: String, value: String, sub: String = "") {
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), horizontalArrangement = Arrangement.SpaceBetween) {
        Row(Modifier.weight(1f)) {
            Text(label, color = pal.soft, fontSize = 17.sp)
            if (sub.isNotEmpty()) Text("  $sub", color = pal.soft, fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp))
        }
        Text(value, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun Gauge(peak: Peak, limit: Int, scale: Double, leftS: Int) {
    val c0 = pal
    val px = with(LocalDensity.current) { 12.sp.toPx() }
    val small = Paint().apply { isAntiAlias = true; textSize = px; color = c0.soft.toArgb(); textAlign = Paint.Align.CENTER }
    val big = Paint().apply { isAntiAlias = true; textSize = px * 3.6f; color = c0.text.toArgb(); typeface = Typeface.DEFAULT_BOLD; textAlign = Paint.Align.CENTER }
    Canvas(Modifier.fillMaxWidth().height(230.dp)) {
        val nc = drawContext.canvas.nativeCanvas
        val w = size.width
        val r = minOf(w * 0.40f, size.height * 0.80f)
        val c = Offset(w / 2f, size.height * 0.78f)
        val tl = Offset(c.x - r, c.y - r)
        val stroke = r * 0.14f
        drawArc(c0.track, 180f, 180f, false, tl, Size(2 * r, 2 * r), style = Stroke(stroke, cap = StrokeCap.Butt))
        val frac = (peak.projW / 1000.0 / scale).coerceIn(0.0, 1.0).toFloat()
        drawArc(if (peak.projW > limit) c0.bad else c0.good, 180f, 180f * frac, false, tl, Size(2 * r, 2 * r), style = Stroke(stroke, cap = StrokeCap.Butt))
        fun tick(wv: Int, color: Color, label: String, dy: Float) {
            val a = PI * (1 - (wv / 1000.0 / scale).coerceIn(0.0, 1.0))
            val p1 = Offset(c.x + (r - stroke * 0.7f) * cos(a).toFloat(), c.y - (r - stroke * 0.7f) * sin(a).toFloat())
            val p2 = Offset(c.x + (r + stroke * 0.7f) * cos(a).toFloat(), c.y - (r + stroke * 0.7f) * sin(a).toFloat())
            drawLine(color, p1, p2, 5f)
            val tp = Offset(c.x + (r + stroke * 1.3f) * cos(a).toFloat(), c.y - (r + stroke * 1.3f) * sin(a).toFloat())
            nc.drawText(label, tp.x, tp.y + dy, small)
        }
        tick(peak.floorW, c0.tickFloor, kw(peak.floorW).trimEnd('0').trimEnd('.'), 0f)
        if (limit > peak.floorW) tick(limit, c0.bad, "peak", 0f)
        nc.drawText("0", c.x - r + stroke / 2f, c.y + px * 1.6f, small)
        nc.drawText("%.0f".us(scale), c.x + r - stroke / 2f, c.y + px * 1.6f, small)
        nc.drawText(kw(peak.projW), c.x, c.y - r * 0.18f, big)
        val q0 = (System.currentTimeMillis() / 1000L) / 900L * 900L
        val f = java.text.SimpleDateFormat("HH:mm", Locale.US)
        val span = "${f.format(java.util.Date(q0 * 1000L))} – ${f.format(java.util.Date((q0 + 900L) * 1000L))} · ${leftS / 60}:${"%02d".us(leftS % 60)} left"
        nc.drawText(span, c.x, c.y + px * 0.4f - r * 0.0f, small)
    }
}

@Composable
private fun Bars(peak: Peak) {
    val c0 = pal
    val px = with(LocalDensity.current) { 12.sp.toPx() }
    val label = Paint().apply { isAntiAlias = true; textSize = px; color = c0.soft.toArgb(); textAlign = Paint.Align.CENTER }
    val now = java.util.Calendar.getInstance().let { it.get(java.util.Calendar.YEAR) * 100 + it.get(java.util.Calendar.MONTH) + 1 }
    Canvas(Modifier.fillMaxWidth().height(130.dp)) {
        val nc = drawContext.canvas.nativeCanvas
        val top = 6f
        val base = size.height - px * 1.8f
        val vmax = max(max(peak.floorW, peak.months.maxOfOrNull { it.second } ?: 0), 1000) * 1.05f
        val n = peak.months.size.coerceAtLeast(1)
        val slot = size.width / n
        val bw = slot * 0.78f
        fun y(w: Float) = base - (base - top) * w / vmax
        peak.months.forEachIndexed { i, (ym, w) ->
            val x = slot * i + (slot - bw) / 2f
            if (w > 0) drawRect(if (ym == now) c0.barNow else c0.barOld, Offset(x, y(w.toFloat())), Size(bw, base - y(w.toFloat())))
            else drawRect(c0.barNone, Offset(x, base - 4f), Size(bw, 4f))
            nc.drawText(monthName(ym).take(1), slot * i + slot / 2f, size.height - px * 0.4f, label)
        }
        val dash = androidx.compose.ui.graphics.PathEffect.dashPathEffect(floatArrayOf(8f, 8f))
        drawLine(c0.floorLine, Offset(0f, y(peak.floorW.toFloat())), Offset(size.width, y(peak.floorW.toFloat())), 2f, pathEffect = dash)
        drawLine(c0.baseLine, Offset(0f, base), Offset(size.width, base), 2f)
    }
}
