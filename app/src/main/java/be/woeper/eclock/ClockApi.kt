package be.woeper.eclock

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

/** The 32 x 8 display. rows[0] is the top row; pixel x of a row is bit (31 - x), so the left pixel is the highest bit. */
class Frame(val rows: IntArray) {
    fun on(x: Int, y: Int): Boolean = ((rows[y] ushr (31 - x)) and 1) == 1
}

/** The last 24 hours, one slot every [step] seconds, oldest first. Null = no value. [end] is the local time of the newest slot, in seconds. */
class Hist(val step: Int, val end: Long, val temp: List<Float?>, val hum: List<Float?>)

/** The readings of /json (the clock sends the numbers as text). */
class Info(
    val name: String, val temp: String, val hum: String, val min: String, val max: String,
    val version: String, val blue: Boolean?,                  // blue / version come with firmware 2.5.5 or later, else empty / null
    val track24: Boolean, val showAbs: Boolean, val absMin: String, val absMax: String,
    val model: String = ""                                     // "eClock32" or "eClock" when the firmware says it (model / type / hw), else empty
)

/** /peakdata: the quarter hour and month peaks of the P1 meter (only on a clock with the P1 license). */
class Peak(
    val ok: Boolean, val elapsedS: Int, val avgW: Int, val projW: Int, val nowW: Int,
    val monthW: Int, val monthAt: String, val avg12W: Int, val billW: Int, val billN: Int,
    val rate: Double, val vat: Double, val floorW: Int, val months: List<Pair<Int, Int>>, val yearStart: Int
)

class ClockApi {
    private val streamClient = OkHttpClient.Builder()
        .connectTimeout(4, TimeUnit.SECONDS)
        .readTimeout(40, TimeUnit.SECONDS)      // the clock sends a ping every 15 seconds
        .build()
    private val plainClient = streamClient.newBuilder()
        .readTimeout(6, TimeUnit.SECONDS)
        .build()

    /** Live frames from http://host:81/ (server-sent events). Reconnects by itself, one second after a break. */
    fun frames(host: String): Flow<Frame> = flow {
        while (currentCoroutineContext().isActive) {
            val call = streamClient.newCall(Request.Builder().url("http://$host:81/").build())
            val job = currentCoroutineContext()[Job]
            val stopper = job?.invokeOnCompletion { call.cancel() }   // lets a cancel break the blocking read
            try {
                call.execute().use { resp ->
                    val src = resp.body?.source() ?: return@use
                    while (currentCoroutineContext().isActive) {
                        val line = src.readUtf8Line() ?: break
                        if (line.startsWith("data:")) parseFrame(line.substring(5).trim())?.let { emit(it) }
                    }
                }
            } catch (e: IOException) {
                // the clock is off, rebooting or out of reach: try again below
            } finally {
                stopper?.dispose()
            }
            delay(1000)
        }
    }.flowOn(Dispatchers.IO)

    private fun parseFrame(json: String): Frame? = try {
        val r = JSONObject(json).getJSONArray("r")
        if (r.length() != 8) null else Frame(IntArray(8) { r.getString(it).toLong(16).toInt() })
    } catch (e: Exception) { null }

    private suspend fun get(url: String): String = withContext(Dispatchers.IO) {
        plainClient.newCall(Request.Builder().url(url).build()).execute().use { it.body?.string() ?: "" }
    }

    suspend fun hist(host: String): Hist? = try {
        val o = JSONObject(get("http://$host/hist"))
        fun list(name: String): List<Float?> {
            val a = o.optJSONArray(name) ?: return emptyList()
            return List(a.length()) { if (a.isNull(it)) null else a.getInt(it) / 10f }    // tenths of a degree or percent
        }
        Hist(o.getInt("s"), o.getLong("e"), list("t"), list("h"))
    } catch (e: Exception) { null }

    /** The colour of the display on the clock's own web page: true = blue modules (square dots), false = red. Read from the main page. */
    suspend fun ledBlue(host: String): Boolean? = try {
        val html = get("http://$host/")
        Regex("""data-b\s*=\s*["']?(\d)""").find(html)?.let { it.groupValues[1] == "1" }
    } catch (e: Exception) { null }

    /**
     * Does this clock have a P1 meter (month peak page)? Null = could not ask.
     * The firmware answers /peakdata on every clock, also without the P1 license, so a 200 alone proves nothing.
     * A clock counts as having P1 only when the answer says so: an explicit licence flag if the firmware sends one,
     * otherwise a meter that is being read (ok) or real values (a month peak, current use, or a month with a peak).
     */
    suspend fun hasPeak(host: String): Boolean? {
        val res = try {
            withContext(Dispatchers.IO) {
                plainClient.newCall(Request.Builder().url("http://$host/peakdata").build()).execute().use { Pair(it.code, it.body?.string() ?: "") }
            }
        } catch (e: IOException) { return null }                                  // clock out of reach: keep what we knew
        if (res.first !in 200..299) return false
        val o = try { JSONObject(res.second) } catch (e: JSONException) { return false }
        val months = o.optJSONArray("months") ?: return false
        for (key in listOf("p1", "has_p1", "p1_license", "license", "licensed", "lic")) if (o.has(key)) return o.optBoolean(key)
        if (o.optBoolean("ok") || o.optInt("age_s", -1) >= 0) return true         // meter read now, or read before (age_s = -1: never)
        if (o.optInt("month_w") > 0 || o.optInt("now_w") > 0 || o.optInt("avg_w") > 0 || o.optInt("avg12_w") > 0) return true
        for (i in 0 until months.length()) {
            val e = months.optJSONArray(i)
            if (e != null && e.length() >= 2 && e.optInt(1) > 0) return true
        }
        return false
    }

    suspend fun info(host: String): Info? = try {
        val o = JSONObject(get("http://$host/json"))
        Info(
            o.optString("description"), o.optString("cur_temp"), o.optString("cur_hum"), o.optString("min_temp"), o.optString("max_temp"),
            o.optString("version"), if (o.has("led_blue")) o.optBoolean("led_blue") else null,
            o.optBoolean("track24", true), o.optBoolean("show_abs", true), o.optString("abs_min_temp"), o.optString("abs_max_temp"),
            ClockModel.from(listOf("model", "type", "hw", "hardware", "board", "device").map { if (o.has(it) && !o.isNull(it)) o.optString(it) else "" }.firstOrNull { it.isNotEmpty() } ?: "")
        )
    } catch (e: Exception) { null }

    suspend fun peak(host: String): Peak? = try {
        val o = JSONObject(get("http://$host/peakdata"))
        val m = o.getJSONArray("months")
        Peak(
            o.optBoolean("ok"), o.optInt("q_elapsed_s"), o.optInt("avg_w"), o.optInt("proj_w"), o.optInt("now_w"),
            o.optInt("month_w"), o.optString("month_at"), o.optInt("avg12_w"), o.optInt("bill_w"), o.optInt("bill_n"),
            o.optDouble("rate"), o.optDouble("vat"), o.optInt("floor_w", 2500),
            List(m.length()) { Pair(m.getJSONArray(it).getInt(0), m.getJSONArray(it).getInt(1)) }, o.optInt("year_start")
        )
    } catch (e: Exception) { null }
}
