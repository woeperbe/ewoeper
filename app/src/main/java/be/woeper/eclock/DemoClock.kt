package be.woeper.eclock

import java.util.Calendar
import java.util.TimeZone
import kotlin.math.PI
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * A built-in clock that needs no hardware: live time on the LED display, a 24 hour chart, readings and P1 month peak data.
 * Its address is "demo"; the app never goes on the network for it. (Same as the iOS DemoClock.)
 */
object DemoClock {
    const val HOST = "demo"
    const val NAME = "Demo eClock"

    // 5 x 7 digits, one string per row, "1" = lit
    private val digits = arrayOf(
        arrayOf("01110", "10001", "10011", "10101", "11001", "10001", "01110"),
        arrayOf("00100", "01100", "00100", "00100", "00100", "00100", "01110"),
        arrayOf("01110", "10001", "00001", "00010", "00100", "01000", "11111"),
        arrayOf("11111", "00010", "00100", "00010", "00001", "10001", "01110"),
        arrayOf("00010", "00110", "01010", "10010", "11111", "00010", "00010"),
        arrayOf("11111", "10000", "11110", "00001", "00001", "10001", "01110"),
        arrayOf("00110", "01000", "10000", "11110", "10001", "10001", "01110"),
        arrayOf("11111", "00001", "00010", "00100", "01000", "01000", "01000"),
        arrayOf("01110", "10001", "10001", "01110", "10001", "10001", "01110"),
        arrayOf("01110", "10001", "10001", "01111", "00001", "00010", "01100"),
    )
    private val cGlyph = arrayOf("0111", "1000", "1000", "1000", "1000", "1000", "0111")
    private val degGlyph = arrayOf("010", "101", "010", "000", "000", "000", "000")

    // One screen is 32 columns, each a bit mask of its 8 rows (bit y = row y).
    private fun blank() = IntArray(32)

    private fun put(glyph: Array<String>, x0: Int, cols: IntArray) {
        for ((y, row) in glyph.withIndex()) for ((x, ch) in row.withIndex()) {
            if (ch == '1' && x0 + x in 0..31) cols[x0 + x] = cols[x0 + x] or (1 shl y)
        }
    }

    /** HH:MM, colon on or off. */
    private fun timeScreen(h: Int, m: Int, colon: Boolean): IntArray {
        val c = blank()
        put(digits[h / 10], 3, c); put(digits[h % 10], 9, c)
        if (colon) c[15] = c[15] or (1 shl 2) or (1 shl 4)
        put(digits[m / 10], 17, c); put(digits[m % 10], 23, c)
        return c
    }

    /** 21.4°C */
    private fun tempScreen(t: Double): IntArray {
        val c = blank()
        val tenths = Math.round(min(max(t, 0.0), 99.9) * 10).toInt()
        val a = tenths / 100
        val b = (tenths / 10) % 10
        val d = tenths % 10
        var x = 2
        if (a > 0) put(digits[a], x, c)
        x += 6
        put(digits[b], x, c); x += 6
        c[x] = c[x] or (1 shl 6); x += 2                       // decimal point
        put(digits[d], x, c); x += 6
        put(degGlyph, x, c); x += 4
        put(cGlyph, x, c)
        return c
    }

    private fun toFrame(cols: IntArray): Frame {
        val rows = IntArray(8)
        for (x in 0 until 32) for (y in 0 until 8) if (cols[x] and (1 shl y) != 0) rows[y] = rows[y] or (1 shl (31 - x))
        return Frame(rows)
    }

    private fun slide(a: IntArray, b: IntArray, f: Double): IntArray {      // f 0..1: a moves out to the left, b comes in
        val o = (f * 32).toInt().coerceIn(0, 32)
        return (a + b).copyOfRange(o, o + 32)
    }

    /** Like the clock: the time for 8 s, scroll left to the temperature, hold it 5 s, scroll left back to the time. */
    fun frame(): Frame {
        val cal = Calendar.getInstance()
        val time = timeScreen(cal.get(Calendar.HOUR_OF_DAY), cal.get(Calendar.MINUTE), cal.get(Calendar.MILLISECOND) < 500)
        val reading = tempScreen(temp(localNow().toDouble()))
        val hold1 = 8.0; val scroll = 1.6; val hold2 = 5.0
        val cycle = hold1 + scroll + hold2 + scroll
        val t = (System.currentTimeMillis() / 1000.0) % cycle
        if (t < hold1) return toFrame(time)
        if (t < hold1 + scroll) return toFrame(slide(time, reading, (t - hold1) / scroll))
        if (t < hold1 + scroll + hold2) return toFrame(reading)
        return toFrame(slide(reading, time, (t - hold1 - scroll - hold2) / scroll))
    }

    private fun temp(t: Double): Double {                       // t = local seconds of the day
        val d = t / 86400 * 2 * PI
        return 20.5 + 2.2 * sin(d - 2.0) + 0.3 * sin(d * 7) + 0.15 * sin(d * 23)
    }

    private fun hum(t: Double): Double {
        val d = t / 86400 * 2 * PI
        return 52 - 6 * sin(d - 2.0) + 1.5 * sin(d * 5)
    }

    private fun localNow(): Long {
        val ms = System.currentTimeMillis()
        return ms / 1000 + TimeZone.getDefault().getOffset(ms) / 1000
    }

    fun hist(): Hist {
        val step = 300L
        val end = localNow() / step * step
        val t = ArrayList<Float?>(288)
        val hm = ArrayList<Float?>(288)
        for (i in 0 until 288) {
            val s = (end - (287 - i) * step).toDouble()
            t.add(Math.round(temp(s) * 10) / 10f)
            hm.add(Math.round(hum(s) * 10) / 10f)
        }
        return Hist(step.toInt(), end, t, hm)
    }

    fun info(): Info {
        val h = hist()
        val now = localNow().toDouble()
        val ts = h.temp.filterNotNull()
        return Info(
            NAME, "%.1f".us(temp(now)), "%.0f".us(hum(now)),
            "%.1f".us(ts.minOrNull() ?: 18f), "%.1f".us(ts.maxOrNull() ?: 23f),
            "demo", false, true, true, "12.4", "27.9"
        )
    }

    fun peak(): Peak {
        val now = System.currentTimeMillis() / 1000
        val elapsed = (now % 900).toInt()
        val wobble = sin(now / 40.0) * 400
        val nowW = (1600 + wobble + sin(now / 7.0) * 250).toInt()
        val avgW = (1450 + sin((now / 900).toDouble()) * 500).toInt()
        val projW = if (elapsed > 0) (avgW * elapsed + nowW * (900 - elapsed)) / 900 else nowW
        val c = Calendar.getInstance()
        val year = c.get(Calendar.YEAR)
        val month = c.get(Calendar.MONTH) + 1
        val peaks = intArrayOf(3120, 2890, 2640, 2410, 2500, 2380, 2290, 2350, 2560, 2770, 3010, 2950)
        val months = (1..12).map { m -> Pair(year * 100 + m, if (m < month) peaks[m - 1] else if (m == month) 2730 else -1) }
        val used = months.map { it.second }.filter { it > 0 }
        val avg12 = if (used.isEmpty()) 0 else used.sum() / used.size
        val day = max(1, c.get(Calendar.DAY_OF_MONTH) - 1)
        return Peak(
            true, elapsed, avgW, projW, nowW, 2730, "%d-%02d-%02d 18:45".us(year, month, day),
            avg12, avg12, used.size, 56.93, 6.0, 2500, months, year * 100 + 1
        )
    }
}
