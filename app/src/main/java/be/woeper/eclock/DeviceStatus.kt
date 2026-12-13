package be.woeper.eclock

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.jsoup.Jsoup
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

// The device's own status page (/status) as a native screen.
//
// The ESP8266 eClock, the eClock32, the eSensor32 and the eSensorDual32 all build /status from the same blocks:
// a glance row (div.pills > span.pill, class "ok" = good, no class = a warning, class "n" = plain information),
// groups (div.sh.g > h3: Firmware, Flash memory, Hardware, Running, Data sources, Time, Network ...) and
// label / value lines (div.kv > span + b). The app reads those blocks, so whatever a firmware shows on its
// status page shows up here, in the same order.

enum class PillLevel { GOOD, WARN, INFO }
class StatusPill(val text: String, val level: PillLevel)
class StatusGroup(val title: String, val lines: MutableList<Pair<String, String>> = mutableListOf())
class DeviceStatusPage(val pills: List<StatusPill>, val groups: List<StatusGroup>)

object StatusPageReader {
    /** Null when the page has no status lines (an older firmware). */
    fun read(html: String): DeviceStatusPage? {
        val doc = Jsoup.parse(html)
        val all = doc.getAllElements()
        val pills = all.filter { it.tagName() == "span" && it.hasClass("pill") && it.parent()?.hasClass("pills") == true }
            .mapNotNull { p ->
                val t = p.text().trim()
                if (t.isEmpty()) null else StatusPill(t, if (p.hasClass("ok")) PillLevel.GOOD else if (p.hasClass("n")) PillLevel.INFO else PillLevel.WARN)
            }
        val groups = mutableListOf<StatusGroup>()
        for (el in all.filter { it.tagName() == "div" && (it.hasClass("kv") || (it.hasClass("sh") && it.hasClass("g"))) }) {
            if (el.hasClass("kv")) {
                val label = el.getAllElements().drop(1).firstOrNull { it.tagName() == "span" }?.text()?.trim() ?: ""
                val value = el.getAllElements().drop(1).firstOrNull { it.tagName() == "b" }?.text()?.trim() ?: ""
                if (label.isEmpty()) continue
                if (groups.isEmpty()) groups.add(StatusGroup(""))
                groups.last().lines.add(Pair(label, value))
            } else {
                val t = el.getAllElements().drop(1).firstOrNull { it.tagName() == "h3" }?.text()?.trim() ?: ""
                if (t.isNotEmpty()) groups.add(StatusGroup(t))
            }
        }
        groups.removeAll { it.lines.isEmpty() }
        return if (groups.isEmpty()) null else DeviceStatusPage(pills, groups)
    }

    /** A made-up status page for the demo clock. */
    fun demoHtml(): String = """
        <div class="pills"><span class="pill ok">Time synced</span><span class="pill ok">Wi-Fi Very good</span><span class="pill n">Up 3d 4h 12m</span></div>
        <div class="sh g"><h3>Firmware</h3></div>
        <div class="kv"><span>Firmware version</span><b>2.5.6</b></div>
        <div class="kv"><span>Automatic updates</span><b>On</b></div>
        <div class="sh g"><h3>Hardware</h3></div>
        <div class="kv"><span>Board</span><b>Demo (no hardware)</b></div>
        <div class="kv"><span>Internal temperature</span><b>21.4 &deg;C</b></div>
        <div class="kv"><span>Free heap</span><b>182000 bytes (54 %)</b></div>
        <div class="sh g"><h3>Network</h3></div>
        <div class="kv"><span>Network name</span><b>Demo</b></div>
        <div class="kv"><span>Signal</span><b>Very good (-68 dB)</b></div>
        <div class="kv"><span>IP address</span><b>demo</b></div>
    """.trimIndent()
}

class DeviceStatusModel(val host: String) {
    var page by mutableStateOf<DeviceStatusPage?>(null); private set
    var error by mutableStateOf<String?>(null); private set
    var loading by mutableStateOf(false); private set
    var autoRefresh by mutableStateOf(false)
    var updated by mutableStateOf<Date?>(null); private set

    private val client = OkHttpClient.Builder().connectTimeout(5, TimeUnit.SECONDS).readTimeout(15, TimeUnit.SECONDS).build()

    suspend fun load() {
        if (loading) return
        loading = true
        try {
            val html: String
            if (host == DemoClock.HOST) html = StatusPageReader.demoHtml()
            else {
                val r = withContext(Dispatchers.IO) {
                    try {
                        client.newCall(Request.Builder().url("http://$host/status").build()).execute().use { Pair(it.code, it.body?.string() ?: "") }
                    } catch (e: IOException) { null } catch (e: IllegalArgumentException) { null }
                }
                if (r == null) { error = "The device did not answer. Check that it is on and on the same network."; return }
                if (r.first !in 200..299) { error = "The device answered HTTP ${r.first} for its status page."; return }
                html = r.second
            }
            val p = StatusPageReader.read(html)
            if (p == null) { error = "This device's status page could not be read. It needs a current eClock, eClock32, eSensor32 or eSensorDual32 firmware."; return }
            page = p
            error = null
            updated = Date()
        } finally { loading = false }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DeviceStatusScreen(host: String, name: String, kind: DeviceKind, onClose: () -> Unit) {
    val m = remember(host) { DeviceStatusModel(host) }
    val scope = rememberCoroutineScope()
    val uri = LocalUriHandler.current
    val title = when (kind) { DeviceKind.CLOCK -> "Clock status"; DeviceKind.SENSOR -> "Sensor status"; DeviceKind.DUAL -> "Device status" }
    BackHandler { onClose() }
    LaunchedEffect(host) { m.load() }
    LaunchedEffect(host) {                                   // every 5 seconds while the switch is on, as on the web page
        while (true) { delay(5000); if (m.autoRefresh) m.load() }
    }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(width = 84.dp, height = 40.dp), contentAlignment = Alignment.CenterStart) { TextButton(onClose) { Text("Close") } }
            Text(title, fontSize = 18.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center, modifier = Modifier.weight(1f))
            Box(Modifier.size(width = 84.dp, height = 40.dp), contentAlignment = Alignment.CenterEnd) {
                if (m.loading) CircularProgressIndicator(Modifier.size(20.dp).padding(end = 4.dp), strokeWidth = 2.dp)
                else TextButton({ scope.launch { m.load() } }) { Text("Refresh") }
            }
        }
        val p = m.page
        val err = m.error
        when {
            p != null -> Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(name, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                if (p.pills.isNotEmpty()) FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (pill in p.pills) {
                        val c = when (pill.level) { PillLevel.GOOD -> pal.good; PillLevel.WARN -> pal.barNow; PillLevel.INFO -> pal.soft }
                        Text(pill.text, color = c, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.border(BorderStroke(1.dp, c.copy(alpha = 0.7f)), CircleShape).padding(horizontal = 10.dp, vertical = 4.dp))
                    }
                }
                if (err != null) Text(err, color = pal.bad, fontSize = 13.sp)          // the last refresh failed: keep the values, say so
                for (g in p.groups) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (g.title.isNotEmpty()) Text(g.title, color = pal.soft, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                        Column(
                            Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(pal.track.copy(alpha = 0.45f)).padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            for ((label, value) in g.lines) Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                Text(label, color = pal.soft, fontSize = 15.sp, modifier = Modifier.weight(1f))
                                Text(value, fontSize = 15.sp, fontWeight = FontWeight.Medium, textAlign = TextAlign.End, modifier = Modifier.weight(1f))
                            }
                        }
                    }
                }
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(pal.track.copy(alpha = 0.45f)).padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("Refresh every 5 seconds")
                        m.updated?.let { Text("Read at " + SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(it), color = pal.soft, fontSize = 13.sp) }
                    }
                    Switch(m.autoRefresh, { m.autoRefresh = it })
                }
            }
            err != null -> Column(Modifier.fillMaxSize().padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(err)
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Button({ scope.launch { m.load() } }) { Text("Try again") }
                    if (host != DemoClock.HOST) TextButton({ runCatching { uri.openUri("http://$host/status") } }) { Text("Open the status web page") }
                }
            }
            else -> Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                CircularProgressIndicator()
                Text("Reading the status of the ${kind.word} ...", color = pal.soft, fontSize = 13.sp, modifier = Modifier.padding(top = 10.dp))
            }
        }
    }
}
