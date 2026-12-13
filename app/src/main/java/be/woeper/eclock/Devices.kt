package be.woeper.eclock

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.jsoup.parser.Parser
import java.io.IOException
import java.util.concurrent.TimeUnit

/** Which kind of clock: eClock32 or eClock. Read from the mDNS name (eCLOCK32_xxxxxx or eCLOCK_xxxxxx) or from /json. */
object ClockModel {
    fun from(text: String): String {
        val t = text.lowercase()
        if (t.contains("eclock32") || t.contains("eclock 32") || t.contains("eclock-32")) return "eClock32"
        if (t.startsWith("eclock")) return "eClock"
        return ""
    }
}

/** The kinds of device the app can show. Stored with each saved device. */
enum class DeviceKind(val raw: String, val product: String, val word: String) {
    CLOCK("clock", "eClock32", "clock"),        // eClock32 / eClock: LED matrix stream, /json, /peakdata
    SENSOR("sensor", "eSensor32", "sensor"),    // eSensor32: one sensor (temperature, humidity when it has it), LED displays, /live
    DUAL("dual", "eSensorDual32", "device");    // eSensorDual32: two temperature sensors, two 7-segment displays, /live

    companion object {
        /** Read from an mDNS name or the firmware's own product name: eCLOCK32_xxxxxx, eSENSOR32_xxxxxx, eSENDUAL_xxxxxx. */
        fun from(text: String): DeviceKind? {
            val t = text.lowercase()
            if (t.startsWith("esendual") || t.contains("esensordual")) return DUAL
            if (t.startsWith("esensor")) return SENSOR
            if (t.startsWith("eclock")) return CLOCK
            return null
        }
        fun fromRaw(raw: String?): DeviceKind? = entries.firstOrNull { it.raw == raw }
    }
}

/** /live of an eSensor32 (numbers come as text, like the web page uses them). Times are empty while "Show times" is off. */
class SensorLive(
    val t: Float?, val mn: Float?, val mx: Float?, val h: Float?,
    val amn: Float?, val amx: Float?,
    val showsAllTime: Boolean,                      // sa = 1: the LED displays show the all time range
    val now: String, val mnt: String, val mxt: String, val amnt: String, val amxt: String,
    val rssi: Int                                   // 0 = unknown
)

/** /live of an eSensorDual32: both sensors, with the 7-segment pictures of the two displays. */
class DualLive(
    val now: List<Float?>, val min: List<Float?>, val max: List<Float?>,    // vnow0, vnow1 ...
    val seg: List<List<Int>>,                       // seg0, seg1: one byte per digit, bit 0..6 = segments a..g, bit 7 = point
    val minAt: List<String>, val maxAt: List<String>,   // smin0, smin1 ... (empty while "Show times" is off)
    val time: String                                // vtime
)

/** /hist of an eSensorDual32: {"s":300,"e":<local time of the newest slot>,"t":[[sensor 0], [sensor 1]]}, tenths. */
class DualHist(val step: Int, val end: Long, val series: List<List<Float?>>)

/** What the device's main page (/) tells that /live does not: its name, firmware, sensor names and colours. */
class SensorHome(
    val name: String = "",
    val product: String = "",                       // "eSensor32" or "eSensorDual32"
    val version: String = "",
    val hasHum: Boolean = false,                    // eSensor32: the chart has a humidity line
    val showHum: Boolean = false,                   // eSensor32: the top display takes turns with the humidity every 5 seconds
    val names: List<String> = listOf("Sensor 0", "Sensor 1"),              // eSensorDual32
    val colors: List<String> = listOf("#d9341f", "#1a6fd6")                 // eSensorDual32: the chart lines chosen in Setup
)

private fun JSONObject.str(k: String): String = if (!has(k) || isNull(k)) "" else optString(k)
private fun JSONObject.num(k: String): Float? {
    if (!has(k) || isNull(k)) return null
    val d = optDouble(k)
    return if (d.isNaN()) null else d.toFloat()
}
private fun tenths(a: JSONArray?): List<Float?> =
    if (a == null) emptyList() else List(a.length()) { if (a.isNull(it)) null else (a.optDouble(it) / 10.0).toFloat() }

/**
 * Talks to an eSensor32 or an eSensorDual32 over plain HTTP on port 80.
 * Both firmwares serve the same kind of pages as the eClock32: /live (small JSON), /hist (the last 24 hours in 5 minute
 * slots), / (main page), /config + /setup (settings), /reset (minimum and maximum start over) and, on the eSensor32, /pushtest.
 * Their /json lives on the secure port only, so the app does not use it.
 */
class SensorApi {
    private val client = OkHttpClient.Builder()
        .connectTimeout(4, TimeUnit.SECONDS)
        .readTimeout(8, TimeUnit.SECONDS)
        .build()

    /** Code and body, or null when the device did not answer. */
    private suspend fun get(path: String, host: String): Pair<Int, String>? = withContext(Dispatchers.IO) {
        try {
            client.newCall(Request.Builder().url("http://$host$path").build()).execute().use { Pair(it.code, it.body?.string() ?: "") }
        } catch (e: IOException) { null } catch (e: IllegalArgumentException) { null }
    }

    private suspend fun json(path: String, host: String): JSONObject? {
        val r = get(path, host) ?: return null
        if (r.first !in 200..299) return null
        return try { JSONObject(r.second) } catch (e: JSONException) { null }
    }

    /**
     * Which kind of device answers at this address. Null = it did not answer at all (try again later).
     * The eClock32 answers /json on port 80; the sensors do not (theirs is on the secure port), but they answer /live.
     */
    suspend fun probe(host: String): DeviceKind? {
        var answered = false
        get("/json", host)?.let { r ->
            answered = true
            if (r.first in 200..299) {
                val o = try { JSONObject(r.second) } catch (e: JSONException) { null }
                if (o != null && o.has("cur_temp")) return DeviceKind.CLOCK
            }
        }
        get("/live", host)?.let { r ->
            answered = true
            if (r.first in 200..299) {
                val o = try { JSONObject(r.second) } catch (e: JSONException) { null }
                if (o != null) {
                    if (o.has("vnow0")) return DeviceKind.DUAL
                    if (o.has("t")) return DeviceKind.SENSOR
                }
            }
        }
        return if (answered) DeviceKind.CLOCK else null       // something answered that is neither sensor: treat it as a clock
    }

    /** eSensor32 /live. */
    suspend fun live(host: String): SensorLive? {
        val o = json("/live", host) ?: return null
        if (!o.has("t")) return null
        return SensorLive(
            o.num("t"), o.num("mn"), o.num("mx"), o.num("h"), o.num("amn"), o.num("amx"), o.optInt("sa") == 1,
            o.str("now"), o.str("mnt"), o.str("mxt"), o.str("amnt"), o.str("amxt"), o.optInt("r")
        )
    }

    /** eSensorDual32 /live. */
    suspend fun liveDual(host: String): DualLive? {
        val o = json("/live", host) ?: return null
        if (!o.has("vnow0")) return null
        return DualLive(
            listOf(o.num("vnow0"), o.num("vnow1")), listOf(o.num("vmin0"), o.num("vmin1")), listOf(o.num("vmax0"), o.num("vmax1")),
            listOf(segBytes(o.str("seg0")), segBytes(o.str("seg1"))),
            listOf(o.str("smin0"), o.str("smin1")), listOf(o.str("smax0"), o.str("smax1")), o.str("vtime")
        )
    }

    /** eSensor32 /hist: the same shape as the eClock32's ("h" only when the sensor has humidity). */
    suspend fun hist(host: String): Hist? {
        val o = json("/hist", host) ?: return null
        if (!o.has("s") || !o.has("e")) return null
        return Hist(o.optInt("s"), o.optDouble("e", 0.0).toLong(), tenths(o.optJSONArray("t")), tenths(o.optJSONArray("h")))
    }

    /** eSensorDual32 /hist. */
    suspend fun histDual(host: String): DualHist? {
        val o = json("/hist", host) ?: return null
        val t = o.optJSONArray("t") ?: return null
        if (!o.has("s")) return null
        return DualHist(o.optInt("s"), o.optDouble("e", 0.0).toLong(), List(t.length()) { tenths(t.optJSONArray(it)) })
    }

    private fun first(pattern: String, s: String): String? =
        Regex(pattern, RegexOption.DOT_MATCHES_ALL).find(s)?.groupValues?.get(1)?.let { Parser.unescapeEntities(it, false) }

    /** Name, firmware, sensor names and chart colours, read from the main page. */
    suspend fun home(host: String): SensorHome? {
        val r = get("/", host) ?: return null
        if (r.first !in 200..299) return null
        val html = r.second
        val name = first("<div class=\"brand\"><b>(.*?)</b>", html) ?: ""
        var product = ""; var version = ""
        Regex("(eSensor(?:Dual)?32) (\\d+(?:\\.\\d+)+)").find(html)?.let { product = it.groupValues[1]; version = it.groupValues[2] }
        val names = mutableListOf("Sensor 0", "Sensor 1")
        val colors = mutableListOf("#d9341f", "#1a6fd6")
        for (i in 0..1) {
            first("data-n$i=\"([^\"]*)\"", html)?.takeIf { it.isNotEmpty() }?.let { names[i] = it }
            first("data-c$i=\"(#[0-9a-fA-F]{6})\"", html)?.let { colors[i] = it }
        }
        return SensorHome(
            name, product, version,
            hasHum = first("id=\"chart\" data-h=\"(\\d)\"", html) == "1",
            showHum = first("data-sh=\"(\\d)\"", html) == "1",
            names = names, colors = colors
        )
    }

    /** Starts today's (and on the eSensor32 the all time) minimum and maximum over from now. True = done. */
    suspend fun reset(host: String): Boolean {
        val r = get("/reset", host) ?: return false
        return r.first in 200..299 && !r.second.contains("Not reset")
    }

    companion object {
        /** "00408766" -> [0x00, 0x40, 0x87, 0x66] */
        fun segBytes(hex: String): List<Int> = hex.chunked(2).filter { it.length == 2 }.mapNotNull { it.toIntOrNull(16) }
    }
}
