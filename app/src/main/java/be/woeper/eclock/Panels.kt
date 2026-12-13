package be.woeper.eclock

import android.graphics.Paint
import android.graphics.Typeface
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/** The LED display, in the colours of the clock's own web page: red round dots, or blue square dots for blue modules. */
@Composable
fun DisplayPanel(frame: Frame?, blue: Boolean, modifier: Modifier = Modifier) {
    val bg = if (blue) Color(0xFF02030C) else Color(0xFF050505)
    val on = if (blue) Color(0xFFA9C6FF) else Color(0xFFFF8A1C)
    val glow = if (blue) Color(0x551F3DFF) else Color(0x55FF3B00)
    val off = if (blue) Color(0xFF0C1030) else Color(0xFF1C1C1C)
    Canvas(modifier.fillMaxWidth().aspectRatio(32f / 9f)) {
        drawRoundRect(bg, cornerRadius = CornerRadius(16f, 16f))
        val pad = size.width * 0.02f
        val cell = (size.width - 2 * pad) / 32f
        val top = (size.height - cell * 8) / 2f
        for (y in 0 until 8) for (x in 0 until 32) {
            val lit = frame != null && frame.on(x, y)
            val c = Offset(pad + cell * (x + 0.5f), top + cell * (y + 0.5f))
            if (blue) {
                val g = cell * 0.09f
                val tl = Offset(pad + cell * x + g, top + cell * y + g)
                if (lit) drawCircle(glow, cell * 0.62f, c)
                drawRect(if (lit) on else off, tl, Size(cell - 2 * g, cell - 2 * g))
            } else {
                if (lit) drawCircle(glow, cell * 0.62f, c)
                drawCircle(if (lit) on else off, cell * 0.36f, c)
            }
        }
    }
}


/** Smoothing, axis rounding and spline helpers for the 24 hour charts (same as the iOS app). */
object Smooth {
    /**
     * Gaussian smoothing over neighbouring slots (sigma in slots of 5 min). The clock reports in steps of 0.1 to 0.2 degrees,
     * which would otherwise draw as a staircase. Gaps (null) stay gaps.
     */
    fun soften(v: List<Float?>, sigma: Double): List<Float?> {
        val r = ceil(sigma * 3).toInt()
        val w = DoubleArray(r + 1) { exp(-(it * it).toDouble() / (2 * sigma * sigma)) }
        return v.indices.map { i ->
            if (v[i] == null) null
            else {
                var sum = 0.0; var weight = 0.0
                for (k in -r..r) {
                    val j = i + k
                    if (j < 0 || j >= v.size) continue
                    val x = v[j] ?: continue
                    sum += x * w[abs(k)]; weight += w[abs(k)]
                }
                (sum / weight).toFloat()
            }
        }
    }

    class Axis(val min: Float, val max: Float, val decimals: Boolean)

    /** Whole-number axis that splits into 4 equal, readable steps: span 2 -> 0.5 steps, else a multiple of 4. */
    fun axis(lo: Float, hi: Float, minSpan: Float): Axis {
        var a = floor(lo); var b = ceil(hi)
        if (b - a < minSpan) { val e = minSpan - (b - a); a -= floor(e / 2); b = a + minSpan }
        val span = b - a
        if (span <= 2) return Axis(a, a + 2, true)
        val want = ceil(span / 4) * 4
        val extra = want - span
        a -= floor(extra / 2)
        return Axis(a, a + want, false)
    }

    /** Catmull-Rom spline through the points, as cubic Bezier pieces. A null value breaks the line. */
    fun curve(values: List<Float?>, x: (Int) -> Float, y: (Float) -> Float): Path {
        val path = Path()
        var run = ArrayList<Offset>()
        fun flush() {
            if (run.isEmpty()) return
            val first = run[0]
            path.moveTo(first.x, first.y)
            if (run.size == 1) path.lineTo(first.x, first.y)
            for (k in 0 until run.size - 1) {
                val p0 = run[max(k - 1, 0)]; val p1 = run[k]; val p2 = run[k + 1]; val p3 = run[min(k + 2, run.size - 1)]
                path.cubicTo(
                    p1.x + (p2.x - p0.x) / 6, p1.y + (p2.y - p0.y) / 6,
                    p2.x - (p3.x - p1.x) / 6, p2.y - (p3.y - p1.y) / 6,
                    p2.x, p2.y
                )
            }
            run = ArrayList()
        }
        values.forEachIndexed { i, v -> if (v != null) run.add(Offset(x(i), y(v))) else flush() }
        flush()
        return path
    }
}

/** Last 24 hours: temperature (solid, left axis) and humidity (dashed, right axis), drawn as smooth curves. */
@Composable
fun HistChart(hist: Hist?, modifier: Modifier = Modifier) {
    val c0 = pal
    val textPx = with(LocalDensity.current) { 13.dp.toPx() }
    val paint = Paint().apply { isAntiAlias = true; textSize = textPx; color = c0.soft.toArgb(); typeface = Typeface.DEFAULT }
    Canvas(modifier.fillMaxWidth().height(230.dp)) {
        val left = textPx * 2.8f
        val right = size.width - textPx * 3.2f
        val top = textPx * 0.6f
        val bottom = size.height - textPx * 1.9f
        val n = hist?.temp?.size ?: 0
        if (hist == null || n < 2) return@Canvas
        val temp = Smooth.soften(hist.temp, 3.0)
        val hum = Smooth.soften(hist.hum.take(n), 2.0)
        val t = temp.filterNotNull()
        val h = hum.filterNotNull()
        if (t.isEmpty()) return@Canvas
        val tAxis = Smooth.axis(t.min(), t.max(), 2f)
        val hAxis = if (h.isEmpty()) Smooth.Axis(0f, 100f, false) else Smooth.axis(h.min(), h.max(), 4f)
        fun xAt(i: Int) = left + (right - left) * i / (n - 1)
        fun yT(v: Float) = bottom - (bottom - top) * (v - tAxis.min) / (tAxis.max - tAxis.min)
        fun yH(v: Float) = bottom - (bottom - top) * (v - hAxis.min) / (hAxis.max - hAxis.min)
        val nc = drawContext.canvas.nativeCanvas
        val thin = 1.dp.toPx()

        for (k in 0..4) {                                    // horizontal grid with both scales
            val y = bottom - (bottom - top) * k / 4f
            drawLine(c0.grid, Offset(left, y), Offset(right, y), thin)
            paint.textAlign = Paint.Align.RIGHT
            nc.drawText((if (tAxis.decimals) "%.1f°" else "%.0f°").us(tAxis.min + (tAxis.max - tAxis.min) * k / 4f), left - 6.dp.toPx(), y + textPx / 3f, paint)
            if (h.isNotEmpty()) {                            // a sensor without humidity: no right scale
                paint.textAlign = Paint.Align.LEFT
                nc.drawText((if (hAxis.decimals) "%.1f" else "%.0f").us(hAxis.min + (hAxis.max - hAxis.min) * k / 4f) + "%", right + 6.dp.toPx(), y + textPx / 3f, paint)
            }
        }
        for (i in 0 until n) {                               // vertical grid every 3 hours
            val s = hist.end - (n - 1 - i).toLong() * hist.step
            if (s % 10800L == 0L) {
                drawLine(c0.grid, Offset(xAt(i), top), Offset(xAt(i), bottom), thin)
                paint.textAlign = Paint.Align.CENTER
                nc.drawText("%02dh".us((s / 3600L) % 24), xAt(i), bottom + textPx * 1.1f + textPx / 3f, paint)
            }
        }
        if (h.isNotEmpty()) drawPath(Smooth.curve(hum, ::xAt, ::yH), c0.hum,
            style = Stroke(1.8.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round, pathEffect = PathEffect.dashPathEffect(floatArrayOf(5.dp.toPx(), 4.dp.toPx()))))
        drawPath(Smooth.curve(temp, ::xAt, ::yT), c0.temp, style = Stroke(2.6.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
        val last = temp.indexOfLast { it != null }
        if (last >= 0) drawCircle(c0.temp, 4.5.dp.toPx(), Offset(xAt(last), yT(temp[last]!!)))
    }
}

/** The key under the chart: a short solid red line for temperature, a dashed blue one for humidity. */
@Composable
fun ChartLegend(showHum: Boolean = true) {
    val c0 = pal
    @Composable fun sample(color: Color, dashed: Boolean) {
        Canvas(Modifier.width(26.dp).height(10.dp)) {
            val y = size.height / 2
            drawLine(color, Offset(0f, y), Offset(size.width, y), (if (dashed) 1.8.dp else 2.6.dp).toPx(), StrokeCap.Round,
                pathEffect = if (dashed) PathEffect.dashPathEffect(floatArrayOf(5.dp.toPx(), 4.dp.toPx())) else null)
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(18.dp), verticalAlignment = Alignment.CenterVertically) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) { sample(c0.temp, false); Text("Temperature", color = c0.soft, fontSize = 15.sp) }
        if (showHum) Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) { sample(c0.hum, true); Text("Humidity", color = c0.soft, fontSize = 15.sp) }
    }
}

private val DotColor = Color(0xFFD9601A)

/** One range line: label, minimum, a track with a dot at the current value (and its value above), maximum. */
@Composable
fun RangeRow(label: String, min: Float?, max: Float?, current: Float?, modifier: Modifier = Modifier) {
    val c0 = pal
    val textPx = with(LocalDensity.current) { 15.dp.toPx() }
    val bold = Paint().apply { isAntiAlias = true; textSize = textPx * 1.15f; color = c0.text.toArgb(); typeface = Typeface.DEFAULT_BOLD; textAlign = Paint.Align.CENTER }
    val soft = Paint().apply { isAntiAlias = true; textSize = textPx; color = c0.soft.toArgb() }
    val white = Paint().apply { isAntiAlias = true; textSize = textPx * 1.1f; color = c0.text.toArgb(); typeface = Typeface.DEFAULT_BOLD }
    Canvas(modifier.fillMaxWidth().height(64.dp)) {
        val nc = drawContext.canvas.nativeCanvas
        val mid = size.height * 0.68f
        nc.drawText(label, 0f, mid + textPx / 3f, white)
        if (min == null || max == null || current == null) return@Canvas
        val minText = "%.1f°".us(min); val maxText = "%.1f°".us(max)
        val left = (if (label.isEmpty()) 0f else textPx * 5.2f) + soft.measureText(minText) + 12f
        val right = size.width - soft.measureText(maxText) - 12f
        nc.drawText(minText, left - soft.measureText(minText) - 12f, mid + textPx / 3f, soft)
        nc.drawText(maxText, right + 12f, mid + textPx / 3f, soft)
        drawLine(c0.track, Offset(left, mid), Offset(right, mid), 5f)
        val f = if (max > min) ((current - min) / (max - min)).coerceIn(0f, 1f) else 0.5f
        val x = left + (right - left) * f
        drawCircle(c0.knob, 15f, Offset(x, mid))
        drawCircle(DotColor, 11f, Offset(x, mid))
        nc.drawText("%.1f°C".us(current), x.coerceIn(left, right), mid - 26f, bold)
    }
}
