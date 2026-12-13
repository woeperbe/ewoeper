package be.woeper.eclock

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode
import java.io.IOException
import java.util.concurrent.TimeUnit

// The device's own settings, as its setup page (/config) shows them.
//
// eClock32 firmware 2.5.x builds /config from a few fixed building blocks (SOpen, SGroup, RSwitch, RSeg, RText,
// RNum, RSelOpen, the brightness hours, the slogans, the colours) and saves through /setup with plain form fields.
// The app reads that page and turns it into native screens, so every setting the firmware offers shows up here,
// including the P1 sections that only exist on a licensed clock, and new settings in later firmware appear by
// themselves. Saving posts only the fields that changed, the same names the web page uses.

/** What kind of control a field is. */
sealed class FieldKind {
    object Toggle : FieldKind()                                                 // "1" or "0"
    class Choice(val options: List<Pair<String, String>>, val segmented: Boolean) : FieldKind()
    class Str(val maxLen: Int, val mono: Boolean, val secure: Boolean, val decimal: Boolean) : FieldKind()
    class Area(val maxLen: Int) : FieldKind()
    class Num(val min: Double?, val max: Double?, val step: Double?, val unit: String) : FieldKind()
    object Colour : FieldKind()                                                 // "#rrggbb"
}

/** One field on the setup page. */
class SettingField(val name: String, val label: String, val hint: String, val kind: FieldKind)

sealed class SettingItem {
    class Group(val title: String) : SettingItem()
    class Note(val text: String) : SettingItem()
    /** dep: a switch this row belongs to (dimmed while off, or on with depNot). */
    class Field(val field: SettingField, val dep: String?, val depNot: Boolean) : SettingItem()
    /** The 24 hours of the brightness schedule: fields H0 ... H23, each "2" bright, "1" dim, "0" off. */
    class Hours(val names: List<String>) : SettingItem()
    class Placeholders(val chips: List<Pair<String, String>>) : SettingItem()           // ($0, label) for the slogans
    class Action(val label: String, val hint: String, val what: String) : SettingItem() // a "Get it now" button: POST /fetchprices w=what
    class Restart(val label: String, val hint: String) : SettingItem()
    class Test(val label: String, val hint: String, val path: String) : SettingItem()   // eSensor32 "Send test": GET path
    class Link(val label: String, val hint: String, val title: String, val path: String) : SettingItem()   // a part that only works on the web page
}

class SettingSection(val id: String, val title: String, val lead: String, val items: MutableList<SettingItem> = mutableListOf()) {
    val fieldNames: List<String>
        get() = items.flatMap { item ->
            when (item) {
                is SettingItem.Field -> listOf(item.field.name)
                is SettingItem.Hours -> item.names
                else -> emptyList()
            }
        }
}

class SettingsPage {
    val sections = mutableListOf<SettingSection>()
    val values = linkedMapOf<String, String>()          // what the device has now
    val fields = linkedMapOf<String, SettingField>()
}

// ---- Reading the setup page (jsoup does the HTML)

private fun Element.desc(): List<Element> = getAllElements().drop(1)
private fun Element.firstTag(tag: String): Element? = desc().firstOrNull { it.tagName() == tag }
private fun Element.firstWhere(match: (Element) -> Boolean): Element? = desc().firstOrNull(match)
private fun Element.attrOrNull(a: String): String? = if (hasAttr(a)) attr(a) else null

/** All text inside, tags left out, white space folded. */
private fun Element.content(): String {
    val sb = StringBuilder()
    fun walk(n: Node) {
        when (n) {
            is TextNode -> sb.append(n.wholeText)
            is Element -> if (n.tagName() == "br") sb.append(' ') else if (n.tagName() != "script" && n.tagName() != "style") n.childNodes().forEach { walk(it) }
            else -> {}
        }
    }
    walk(this)
    return sb.toString().split(' ', '\n', '\t', '\r').filter { it.isNotEmpty() }.joinToString(" ")
}

object SetupPageReader {
    /** Null when the page is not a setup page (an older firmware or a plain eClock). */
    fun read(html: String): SettingsPage? {
        val doc = Jsoup.parse(html)
        val form = doc.getAllElements().firstOrNull { it.tagName() == "form" && (it.id() == "f" || it.attr("action").endsWith("/setup")) } ?: return null
        val page = SettingsPage()
        for (sec in form.desc().filter { it.tagName() == "section" }) {
            val s = SettingSection(
                sec.id().ifEmpty { "s${page.sections.size}" },
                sec.firstTag("h2")?.content() ?: "",
                sec.firstWhere { it.tagName() == "p" && it.hasClass("lead") }?.content() ?: ""
            )
            for (el in sec.children()) readItem(el, s, page)
            if (s.items.isNotEmpty()) page.sections.add(s)
        }
        return if (page.sections.isEmpty()) null else page
    }

    private fun add(f: SettingField, value: String, s: SettingSection, page: SettingsPage, dep: String? = null, depNot: Boolean = false) {
        if (page.fields.containsKey(f.name)) return            // a name only once
        page.fields[f.name] = f
        page.values[f.name] = value
        s.items.add(SettingItem.Field(f, dep, depNot))
    }

    private fun named(n: Element): List<Element> =
        n.desc().filter { it.tagName() in setOf("input", "select", "textarea") && it.attr("name").isNotEmpty() && it.attr("type").lowercase() != "hidden" }

    private fun readItem(el: Element, s: SettingSection, page: SettingsPage) {
        if (el.hasClass("sh")) {
            if (el.hasClass("g")) el.firstTag("h3")?.content()?.takeIf { it.isNotEmpty() }?.let { s.items.add(SettingItem.Group(it)) }
            return
        }
        if (el.hasClass("row")) { readRow(el, s, page); return }
        if (el.hasClass("day")) {                                 // brightness schedule
            val names = mutableListOf<String>()
            for (r in el.desc().filter { it.tagName() == "input" && it.attr("type") == "radio" }) {
                val n = r.attrOrNull("name") ?: continue
                if (n !in names) { names.add(n); page.values[n] = "2" }
                if (r.hasAttr("checked")) page.values[n] = r.attrOrNull("value") ?: "2"
            }
            if (names.isNotEmpty()) s.items.add(SettingItem.Hours(names))
            return
        }
        if (el.hasClass("pal")) {                                 // info page colours
            for (lab in el.desc().filter { it.tagName() == "label" }) {
                val inp = lab.firstWhere { it.tagName() == "input" && it.attr("type") == "color" } ?: continue
                val n = inp.attrOrNull("name") ?: continue
                val t = lab.firstTag("span")?.content() ?: n
                add(SettingField(n, t, "", FieldKind.Colour), inp.attrOrNull("value") ?: "#ffffff", s, page)
            }
            return
        }
        if (el.hasClass("blk")) {
            val chips = el.desc().filter { it.tagName() == "button" && it.hasClass("chip") }
            if (chips.isNotEmpty()) {
                s.items.add(SettingItem.Placeholders(chips.map { chip ->
                    Pair(chip.attr("data-t"), chip.textNodes().joinToString("") { it.wholeText }.trim())
                }))
                return
            }
            val ta = el.firstWhere { it.tagName() == "textarea" && it.hasAttr("name") }
            if (ta != null) {
                val name = ta.attr("name")
                val label = el.firstTag("b")?.content() ?: name
                val hint = el.firstWhere { it.tagName() == "small" && !it.hasAttr("id") }?.content() ?: ""
                add(SettingField(name, label, hint, FieldKind.Area(ta.attr("maxlength").toIntOrNull() ?: 255)), ta.wholeText(), s, page)
                return
            }
            // tools of the web page itself (month peak import, live answers) carry ids: leave those to the web page
            if (el.firstWhere { it.hasAttr("id") && it.tagName() != "small" } != null) return
            val t = el.content()
            if (t.isNotEmpty()) s.items.add(SettingItem.Note(t))
            return
        }
        if (el.tagName() == "p" && el.hasClass("foot")) { val t = el.content(); if (t.isNotEmpty()) s.items.add(SettingItem.Note(t)) }
    }

    private fun readRow(row: Element, s: SettingSection, page: SettingsPage) {
        val lab = row.firstWhere { it.tagName() == "label" && it.hasClass("lab") }
        val label = lab?.firstTag("b")?.content() ?: ""
        val hint = lab?.firstTag("small")?.content() ?: ""
        val depNot = row.hasAttr("data-ifnot")
        val dep = (row.attrOrNull("data-if") ?: row.attrOrNull("data-ifnot"))?.takeIf { it.isNotEmpty() }
        val ctl = row.firstWhere { it.tagName() == "div" && it.hasClass("ctl") } ?: return
        if (readControl(ctl, label, hint, s, page, dep, depNot)) return
        // rows without a setting: buttons and links
        val pf = ctl.firstWhere { it.tagName() == "button" && it.hasClass("pf") }
        val a = ctl.firstWhere { it.tagName() == "a" && it.attr("href").startsWith("/") }
        when {
            pf != null && pf.hasAttr("data-w") -> s.items.add(SettingItem.Action(label, hint, pf.attr("data-w")))
            ctl.firstWhere { it.tagName() == "button" && it.id() == "restart" } != null -> s.items.add(SettingItem.Restart(label, hint))
            ctl.firstWhere { it.tagName() == "button" && it.id() == "pushtest" } != null -> s.items.add(SettingItem.Test(label, hint, "/pushtest"))
            a != null -> s.items.add(SettingItem.Link(label, hint, a.content(), a.attr("href")))
        }
        // the map picker and the P1 token button need the web page: left out
    }

    /** The setting in one row's control cell. False when the cell has no setting (a button or a link).
     *  twoAsSegments: a select with two options (On / Off, Long / Short) is shown as a segmented control. */
    fun readControl(ctl: Element, label: String, hint: String, s: SettingSection, page: SettingsPage,
                    dep: String? = null, depNot: Boolean = false, twoAsSegments: Boolean = false): Boolean {
        val inputs = named(ctl)
        val first = inputs.firstOrNull() ?: return false
        val name = first.attr("name")
        val type = first.attr("type").ifEmpty { "text" }.lowercase()
        val tag = first.tagName()
        when {
            tag == "input" && type == "checkbox" ->
                add(SettingField(name, label, hint, FieldKind.Toggle), if (first.hasAttr("checked")) (first.attrOrNull("value") ?: "1") else "0", s, page, dep, depNot)
            tag == "input" && type == "radio" -> {
                val opts = mutableListOf<Pair<String, String>>()
                var value = ""
                for (r in inputs.filter { it.attr("name") == name }) {
                    val v = r.attr("value")
                    val text = r.parent()?.firstTag("span")?.content() ?: v
                    opts.add(Pair(v, text))
                    if (r.hasAttr("checked")) value = v
                }
                add(SettingField(name, label, hint, FieldKind.Choice(opts, true)), value, s, page, dep, depNot)
            }
            tag == "select" -> {
                val options = first.desc().filter { it.tagName() == "option" }
                val opts = options.map { Pair(it.attrOrNull("value") ?: it.content(), it.content()) }
                val sel = options.firstOrNull { it.hasAttr("selected") } ?: options.firstOrNull()
                add(SettingField(name, label, hint, FieldKind.Choice(opts, twoAsSegments && opts.size == 2)), sel?.let { it.attrOrNull("value") ?: it.content() } ?: "", s, page, dep, depNot)
            }
            tag == "textarea" ->
                add(SettingField(name, label, hint, FieldKind.Area(first.attr("maxlength").toIntOrNull() ?: 255)), first.wholeText(), s, page, dep, depNot)
            tag == "input" && type == "number" -> {
                val unit = ctl.firstWhere { it.tagName() == "span" && it.hasClass("u") }?.content() ?: ""
                add(SettingField(name, label, hint, FieldKind.Num(first.attr("min").toDoubleOrNull(), first.attr("max").toDoubleOrNull(), first.attr("step").toDoubleOrNull(), unit)),
                    first.attr("value"), s, page, dep, depNot)
            }
            tag == "input" && type == "color" ->
                add(SettingField(name, label, hint, FieldKind.Colour), first.attrOrNull("value") ?: "#ffffff", s, page, dep, depNot)
            else ->                                           // text and password
                add(SettingField(name, label, hint, FieldKind.Str(first.attr("maxlength").toIntOrNull() ?: 64, first.hasClass("mono"), type == "password", first.attr("inputmode") == "decimal")),
                    first.attr("value"), s, page, dep, depNot)
        }
        return true
    }
}

// ---- The ESP8266 eClock (firmware 8.1 and later)
//
// Its /config is only a list of sections (<a href="/config?s=clock"><b>Clock</b><small>...</small></a>), and
// /config?s=<id> shows one section as a plain form that posts to the same /setup as the eClock32. The app reads the
// list, then each section in turn (one request at a time: the clock serves one page at a time).

object ESP8266SetupReader {
    class Entry(val id: String, val title: String, val hint: String)

    /** The sections listed on /config; null when the page is not the ESP8266 eClock's list. */
    fun sections(html: String): List<Entry>? {
        val doc = Jsoup.parse(html)
        val out = mutableListOf<Entry>()
        for (a in doc.getAllElements().filter { it.tagName() == "a" && it.attr("href").startsWith("/config?s=") }) {
            val id = a.attr("href").removePrefix("/config?s=")
            if (id.isEmpty() || out.any { it.id == id }) continue
            out.add(Entry(id, a.firstTag("b")?.content() ?: id, a.firstTag("small")?.content() ?: ""))
        }
        return out.ifEmpty { null }
    }

    /** Reads one section page (/config?s=<id>) into the settings page. False when it holds no setup form. */
    fun read(html: String, entry: Entry, page: SettingsPage): Boolean {
        val doc = Jsoup.parse(html)
        val form = doc.getAllElements().firstOrNull {
            it.tagName() == "form" && it.attr("action").endsWith("/setup") && it.getAllElements().any { x -> x.attr("name") == "back" }
        } ?: return false
        val s = SettingSection(entry.id, entry.title, entry.hint)
        for (el in form.children()) {
            when {
                el.hasClass("sh") -> el.firstTag("h3")?.content()?.takeIf { it.isNotEmpty() }?.let { s.items.add(SettingItem.Group(it)) }
                el.hasClass("row") -> {
                    val ctl = el.firstWhere { it.tagName() == "div" && it.hasClass("c") } ?: continue
                    val lab = el.firstTag("label")
                    val label = lab?.textNodes()?.joinToString("") { it.wholeText }?.trim()?.split(Regex("\\s+"))?.joinToString(" ") ?: ""
                    val hint = lab?.firstTag("small")?.content() ?: ""
                    SetupPageReader.readControl(ctl, label, hint, s, page, twoAsSegments = true)
                }
                el.hasClass("hrs") -> {                           // brightness for each hour
                    val names = mutableListOf<String>()
                    for (sel in el.desc().filter { it.tagName() == "select" }) {
                        val n = sel.attrOrNull("name") ?: continue
                        if (n in names) continue
                        names.add(n)
                        val opts = sel.desc().filter { it.tagName() == "option" }
                        page.values[n] = (opts.firstOrNull { it.hasAttr("selected") } ?: opts.firstOrNull())?.attrOrNull("value") ?: "2"
                    }
                    if (names.isNotEmpty()) s.items.add(SettingItem.Hours(names))
                }
                el.hasClass("tok") -> {                           // slogan placeholders
                    val chips = el.children().mapNotNull { d ->
                        val b = d.firstTag("b") ?: return@mapNotNull null
                        Pair(b.content(), d.textNodes().joinToString("") { it.wholeText }.trim())
                    }
                    if (chips.isNotEmpty()) s.items.add(SettingItem.Placeholders(chips))
                }
                el.hasClass("blk") -> {
                    val ta = el.firstWhere { it.tagName() == "textarea" && it.hasAttr("name") }
                    val n = ta?.attr("name")
                    if (ta != null && n != null && !page.fields.containsKey(n)) {
                        val f = SettingField(n, el.firstTag("label")?.content() ?: n, "", FieldKind.Area(ta.attr("maxlength").toIntOrNull() ?: 255))
                        page.fields[n] = f
                        page.values[n] = ta.wholeText()
                        s.items.add(SettingItem.Field(f, null, false))
                    } else {
                        val t = el.content()
                        if (t.isNotEmpty()) s.items.add(SettingItem.Note(t))
                    }
                }
            }
        }
        // parts that sit outside the settings form on the web page
        if (doc.getAllElements().any { it.tagName() == "input" && it.attr("name") == "reboot" })
            s.items.add(SettingItem.Restart("Restart the clock", "It is back in about 15 seconds."))
        doc.getAllElements().firstOrNull { it.tagName() == "a" && it.attr("href") == "/maintenance" }?.let {
            s.items.add(SettingItem.Link(it.content(), "Backups and restores run on the clock's web page.", "Open", "/maintenance"))
        }
        if (s.items.isNotEmpty()) page.sections.add(s)
        return true
    }
}

// ---- Talking to /config and /setup

class SetupError(message: String) : Exception(message) {
    companion object {
        fun unreachable() = SetupError("The device did not answer. Check that it is on and on the same network.")
        fun notSupported() = SetupError("This device's setup page could not be read. It needs eClock32 firmware 2.5 or later, eClock (ESP8266) firmware 8.1 or later, or a current eSensor32 / eSensorDual32 firmware.")
        fun rejected(code: Int) = SetupError("The device did not accept the change (HTTP $code).")
    }
}

class SetupApi {
    private val client = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)               // the setup page is long and streamed in parts
        .build()

    suspend fun load(host: String): SettingsPage {
        if (host == DemoClock.HOST) return SetupPageReader.read(DemoSettings.html()) ?: throw SetupError.notSupported()
        val body = withContext(Dispatchers.IO) {
            try { client.newCall(Request.Builder().url("http://$host/config").build()).execute().use { it.body?.string() ?: "" } }
            catch (e: IOException) { throw SetupError.unreachable() } catch (e: IllegalArgumentException) { throw SetupError.unreachable() }
        }
        SetupPageReader.read(body)?.let { return it }                         // eClock32, eSensor32, eSensorDual32: one page
        val list = ESP8266SetupReader.sections(body) ?: throw SetupError.notSupported()
        val page = SettingsPage()                                           // ESP8266 eClock: one page per section
        for (e in list) {
            val html = withContext(Dispatchers.IO) {
                try { client.newCall(Request.Builder().url("http://$host/config?s=" + java.net.URLEncoder.encode(e.id, "UTF-8")).build()).execute().use { it.body?.string() ?: "" } }
                catch (x: IOException) { throw SetupError.unreachable() } catch (x: IllegalArgumentException) { throw SetupError.unreachable() }
            }
            ESP8266SetupReader.read(html, e, page)
        }
        if (page.sections.isEmpty()) throw SetupError.notSupported()
        return page
    }

    private suspend fun post(host: String, path: String, pairs: List<Pair<String, String>>): String = withContext(Dispatchers.IO) {
        val form = FormBody.Builder().also { b -> pairs.forEach { b.add(it.first, it.second) } }.build()    // encoded as a browser does it
        try {
            client.newCall(Request.Builder().url("http://$host$path").post(form).build()).execute().use {
                if (it.code !in 200..299) throw SetupError.rejected(it.code)
                it.body?.string() ?: ""
            }
        } catch (e: IOException) { throw SetupError.unreachable() } catch (e: IllegalArgumentException) { throw SetupError.unreachable() }
    }

    /** Saves the changed fields. The device writes them to its flash right away. */
    suspend fun save(host: String, changes: List<Pair<String, String>>) {
        if (changes.isEmpty()) return
        if (host == DemoClock.HOST) { DemoSettings.save(changes); return }
        post(host, "/setup", changes)
    }

    /** The "Get it now" buttons: read a price or the P1 meter now, or send a test notification. Returns the device's answer. */
    suspend fun fetchNow(host: String, what: String): String {
        if (host == DemoClock.HOST) return DemoSettings.fetchAnswer(what)
        return post(host, "/fetchprices", listOf("w" to what)).trim()
    }

    /** The eSensor32's "Send test" (GET /pushtest): sends a Pushover message with the saved settings. The firmware answers 200 "OK", or 500 with the reason. */
    suspend fun test(host: String, path: String): String {
        if (host == DemoClock.HOST) return "Test notification sent"
        return withContext(Dispatchers.IO) {
            try {
                client.newCall(Request.Builder().url("http://$host$path").build()).execute().use {
                    val text = (it.body?.string() ?: "").trim()
                    if (it.code == 200) "Test notification sent" else "Not sent: " + text.ifEmpty { "no reason given" }
                }
            } catch (e: IOException) { "Could not reach the device." } catch (e: IllegalArgumentException) { "No answer from the device." }
        }
    }

    /** Restarts the device (the firmware saves first). It drops the connection while it restarts, so no answer is fine. */
    suspend fun restart(host: String) {
        if (host == DemoClock.HOST) return
        try { post(host, "/setup", listOf("reboot" to "1")) } catch (e: Exception) { /* no answer is fine */ }
    }
}

/** Edits the device's own settings (its setup page) for one device. */
class ClockSettingsModel(
    val host: String,
    val kind: DeviceKind,
    private val scope: CoroutineScope,
    private val onSaved: () -> Unit,
) {
    var page by mutableStateOf<SettingsPage?>(null); private set
    val draft = mutableStateMapOf<String, String>()
    var loading by mutableStateOf(false); private set
    var saving by mutableStateOf(false); private set
    var error by mutableStateOf<String?>(null); private set
    var toast by mutableStateOf<String?>(null)
    val answers = mutableStateMapOf<String, String>()      // the answers of the "Get it now" buttons
    var restarting by mutableStateOf(false); private set
    var testing by mutableStateOf(false); private set
    private val api = SetupApi()

    fun start() { scope.launch { load() } }

    fun changed(name: String): Boolean { val p = page ?: return false; return draft[name] != p.values[name] }

    /** The fields that differ from what the device has, in a fixed order. */
    val changes: List<Pair<String, String>>
        get() {
            val p = page ?: return emptyList()
            return p.values.keys.sorted().mapNotNull { k -> if (draft[k] != p.values[k]) k to (draft[k] ?: "") else null }
        }

    fun changeCount(s: SettingSection): Int = s.fieldNames.count { changed(it) }

    /** A number outside the device's range, or not a number at all. */
    fun invalid(name: String): Boolean {
        val f = page?.fields?.get(name) ?: return false
        val k = f.kind as? FieldKind.Num ?: return false
        val v = (draft[name] ?: "").replace(',', '.').toDoubleOrNull() ?: return true
        return (k.min?.let { v < it } ?: false) || (k.max?.let { v > it } ?: false)
    }

    val anyInvalid: Boolean get() = changes.any { invalid(it.first) }

    suspend fun load() {
        loading = true
        try {
            val p = api.load(host)
            page = p
            draft.clear(); draft.putAll(p.values)
            error = null
        } catch (e: SetupError) {
            error = e.message
        } finally { loading = false }
    }

    fun discard() { page?.let { draft.clear(); draft.putAll(it.values) } }

    suspend fun save(): Boolean {
        val c = changes.map { (k, v) -> if (page?.fields?.get(k)?.kind is FieldKind.Num) k to v.replace(',', '.') else k to v }   // the device wants a dot
        if (c.isEmpty() || anyInvalid || saving) return c.isEmpty()
        saving = true
        return try {
            api.save(host, c)
            load()                                           // read back what the device really stored
            toast = "Saved on the ${kind.word}"
            onSaved()
            true
        } catch (e: SetupError) {
            toast = e.message ?: "Could not save."
            false
        } finally { saving = false }
    }

    fun fetchNow(what: String) {
        scope.launch {
            if (changes.isNotEmpty() && !save()) return@launch            // as on the web page: unsaved changes go first
            answers[what] = "Reading, this can take a few seconds..."
            answers[what] = try { api.fetchNow(host, what) } catch (e: SetupError) { "No answer from the ${kind.word}." }
        }
    }

    /** "Send test" on the eSensor32: unsaved changes first, as on the web page. */
    fun test(path: String) {
        scope.launch {
            if (changes.isNotEmpty() && !save()) return@launch
            testing = true
            toast = "Sending..."
            val answer = api.test(host, path)
            testing = false
            toast = answer
        }
    }

    fun restart() {
        scope.launch {
            if (changes.isNotEmpty() && !save()) return@launch
            restarting = true
            api.restart(host)
            if (host != DemoClock.HOST) {
                delay(9_000)
                for (i in 0 until 25) {                         // back in about 15 seconds; give it up to a minute
                    val up = try { api.load(host); true } catch (e: SetupError) { false }
                    if (up) break
                    delay(2_000)
                }
                load()
            }
            restarting = false
            toast = "The ${kind.word} restarted"
        }
    }
}

/** The setup page of the demo clock: built on the phone in the same form the eClock32 firmware sends from /config, so the settings screens can be tried without a clock. Changes are kept while the app runs. */
object DemoSettings {
    private val values: MutableMap<String, String> = run {
        val v = mutableMapOf(
            "title" to DemoClock.NAME, "language" to "1", "master" to "0", "usedynamicmdns" to "1", "displaytest" to "0", "resetwifi" to "0",
            "ntp" to "pool.ntp.org", "tz" to "CET-1CEST,M3.5.0,M10.5.0/3", "longitude" to "51.128000", "latitude" to "2.696000", "gmt" to "1",
            "showtime" to "1", "showdate" to "1", "datemode" to "0", "dateloops" to "3", "showtemp" to "1", "showhum" to "1", "humcycles" to "2",
            "pressureshow" to "0", "pressureloops" to "3", "showmainslogan" to "1", "mainsloganloops" to "4", "showlogo" to "1", "showifi" to "0",
            "showp1" to "1", "showp1peak" to "1",
            "scrollmodein" to "1", "scrollmodeout" to "1", "font" to "3", "lumhigh" to "7", "lumlow" to "1", "showemu" to "1", "ledblue" to "0",
            "lookdelaytime" to "4000", "lookdelayother" to "2500", "hidedelay" to "200", "runspeed" to "40", "scrollspeed" to "30",
            "usesunstatus" to "0",
            "mainslogan" to "Sunrise \$5, sunset \$6", "guestslogan" to "",
            "tmpcor" to "-0.5", "humcor" to "0.0",
            "caprate" to "53.25", "capvat" to "6.0", "capmonth" to "1",
            "showsuntime" to "1", "addpressure" to "0", "showtimeinhtml" to "1", "showabsminmax" to "1",
            "hcolor1" to "#f5a623", "hcolor2" to "#ff5a4a", "hcolor3" to "#5b8def", "hcolor4" to "#ff5a4a", "hcolor5" to "#2e9e6f",
            "updateenable" to "1", "updateforced" to "0",
        )
        for (h in 0 until 24) v["H$h"] = if (h < 6) "1" else if (h >= 23) "1" else "2"
        v
    }

    fun save(changes: List<Pair<String, String>>) { for ((k, v) in changes) values[k] = v }

    fun fetchAnswer(what: String): String = when (what) {
        "p1" -> "Demo clock: 1234 W now, day rate."
        "elec" -> "Demo clock: 0.287 euro/kWh."
        else -> "The demo clock has no network, so nothing was read."
    }

    // building blocks, as in SetupPage.h
    private val w = StringBuilder()

    private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
    private fun v(n: String) = values[n] ?: ""

    private fun open(id: String, title: String, lead: String) {
        w.append("<section id=\"$id\"><div class=\"sh\"><h2>${esc(title)}</h2>")
        if (lead.isNotEmpty()) w.append("<p class=\"lead\">${esc(lead)}</p>")
        w.append("</div>")
    }
    private fun close() { w.append("</section>") }
    private fun group(t: String) { w.append("<div class=\"sh g\"><h3>${esc(t)}</h3></div>") }
    private fun row(label: String, hint: String, dep: String?) {
        w.append("<div class=\"row")
        if (dep != null) w.append(" sub\"").append(if (dep.startsWith("!")) " data-ifnot=\"${dep.drop(1)}\"" else " data-if=\"$dep\"") else w.append("\"")
        w.append("><label class=\"lab\"><b>${esc(label)}</b>")
        if (hint.isNotEmpty()) w.append("<small>${esc(hint)}</small>")
        w.append("</label><div class=\"ctl\">")
    }
    private fun end() { w.append("</div></div>") }

    private fun sw(label: String, hint: String, n: String, dep: String? = null) {
        row(label, hint, dep)
        w.append("<input type=\"hidden\" name=\"$n\" value=\"0\"><span class=\"sw\"><input type=\"checkbox\" id=\"$n\" name=\"$n\" value=\"1\"${if (v(n) == "1") " checked" else ""}><i></i></span>")
        end()
    }
    private fun seg(label: String, hint: String, n: String, on: String, off: String, dep: String? = null) {
        row(label, hint, dep)
        w.append("<span class=\"seg\"><label><input type=\"radio\" name=\"$n\" value=\"1\"${if (v(n) == "1") " checked" else ""}><span>$on</span></label>")
        w.append("<label><input type=\"radio\" name=\"$n\" value=\"0\"${if (v(n) != "1") " checked" else ""}><span>$off</span></label></span>")
        end()
    }
    private fun text(label: String, hint: String, n: String, max: Int, kind: Int = 0, dep: String? = null) {
        row(label, hint, dep)
        w.append("<input type=\"${if (kind == 2) "password" else "text"}\" id=\"$n\" name=\"$n\" maxlength=\"$max\" value=\"${esc(v(n))}\"")
        if (kind == 1 || kind == 2) w.append(" class=\"mono\"")
        if (kind == 3) w.append(" inputmode=\"decimal\"")
        w.append(">")
        end()
    }
    private fun num(label: String, hint: String, n: String, mn: String, mx: String, step: String, unit: String, dep: String? = null) {
        row(label, hint, dep)
        w.append("<input type=\"number\" id=\"$n\" name=\"$n\" value=\"${v(n)}\" min=\"$mn\" max=\"$mx\" step=\"$step\"><span class=\"u\">$unit</span>")
        end()
    }
    private fun sel(label: String, hint: String, n: String, opts: List<Pair<String, String>>, dep: String? = null) {
        row(label, hint, dep)
        w.append("<select id=\"$n\" name=\"$n\">")
        for ((value, t) in opts) w.append("<option value=\"$value\"${if (value == v(n)) " selected" else ""}>${esc(t)}</option>")
        w.append("</select>")
        end()
    }
    private fun selNum(label: String, hint: String, n: String, a: Int, b: Int, dep: String? = null) =
        sel(label, hint, n, (a..b).map { "$it" to "$it" }, dep)

    /** The page, with the values as they are now. */
    @Synchronized
    fun html(): String {
        w.setLength(0)
        w.append("<!doctype html><html><body><form id=\"f\" method=\"post\" action=\"/setup\">")

        open("clock", "Clock", "The name, language and startup behaviour of this clock.")
        text("Clock name", "Shown at the top of every page.", "title", 40)
        sel("Language", "Day and month names on the display.", "language", listOf("1" to "English", "3" to "French", "2" to "Dutch"))
        sw("Member of the master list", "", "master")
        sw("Dynamic mDNS records", "Applies after a restart.", "usedynamicmdns")
        sw("Test the display at startup", "", "displaytest")
        sw("Forget Wi-Fi on next restart", "The clock then opens its own setup network so you can choose a new one.", "resetwifi")
        close()

        open("place", "Time & place", "Used to keep the time and to calculate sunrise and sunset.")
        text("Time server", "NTP server name.", "ntp", 40, kind = 1)
        text("Time zone", "Standard time zone string, for example CET-1CEST,M3.5.0,M10.5.0/3.", "tz", 40, kind = 1)
        text("Latitude", "Decimal degrees, north is positive. For example 51.128 in Belgium.", "longitude", 20, kind = 3)
        text("Longitude", "Decimal degrees, east is positive. For example 2.696 in Belgium.", "latitude", 20, kind = 3)
        selNum("GMT offset", "Hours.", "gmt", 0, 12)
        close()

        open("show", "On the display", "Choose what the clock cycles through. Where you can set a number of rounds, the item appears once every that many rounds.")
        group("Time and date")
        sw("Time", "", "showtime")
        sw("Date before the time", "", "showdate")
        seg("Date style", "", "datemode", "Long", "Short", dep = "showdate")
        selNum("Show date every", "rounds", "dateloops", 1, 10, dep = "showdate")
        group("Temperature, humidity and pressure")
        sw("Inside temperature", "", "showtemp")
        sw("Humidity", "", "showhum")
        selNum("Show humidity every", "rounds", "humcycles", 1, 10, dep = "showhum")
        sw("Pressure", "", "pressureshow")
        selNum("Show pressure every", "rounds", "pressureloops", 1, 10, dep = "pressureshow")
        group("Messages")
        sw("Main slogan", "", "showmainslogan")
        selNum("Show main slogan every", "rounds", "mainsloganloops", 1, 10, dep = "showmainslogan")
        group("Other")
        sw("Boot logo and IP address", "Shown while the clock starts.", "showlogo")
        sw("Power usage", "Current power from the HomeWizard P1 meter.", "showp1")
        sw("Monthly power peak", "Peak of this month from the HomeWizard P1 meter.", "showp1peak")
        sw("Wi-Fi signal", "", "showifi")
        close()

        open("look", "Display animation", "How the display draws items and how long each one stays.")
        val modes = listOf("None", "Print", "Scroll up", "Scroll down", "Scroll left", "Scroll right", "Slice", "Mesh", "Fade", "Dissolve", "Blinds", "Wipe")
        sel("Animation in", "", "scrollmodein", modes.mapIndexed { i, m -> "$i" to m })
        sel("Animation out", "", "scrollmodeout", modes.mapIndexed { i, m -> "$i" to m })
        sel("Font", "", "font", listOf("1" to "Default", "2" to "Extended", "3" to "Modified", "4" to "Segments"))
        selNum("Bright level", "0 is dimmest, 9 is brightest.", "lumhigh", 0, 9)
        selNum("Dim level", "0 is dimmest, 9 is brightest.", "lumlow", 0, 9)
        seg("Main page shows", "The display emulation, or just the big temperature.", "showemu", "Display", "Temperature")
        seg("Display on the web page", "Colour of the display shown on the main page.", "ledblue", "Blue", "Red")
        num("Time stays for", "0 to 8000.", "lookdelaytime", "0", "8000", "1", "ms")
        num("Other items stay for", "0 to 5000.", "lookdelayother", "0", "5000", "1", "ms")
        num("Pause between items", "0 to 1000.", "hidedelay", "0", "1000", "1", "ms")
        num("Animation speed", "0 to 99.", "runspeed", "0", "99", "1", "")
        num("Long text scroll speed", "0 to 99.", "scrollspeed", "0", "99", "1", "")
        close()

        open("sched", "Brightness schedule", "Pick bright, dim or off for each hour of the day.")
        sw("Follow sunrise and sunset", "Use sunrise and sunset to switch between bright and dim.", "usesunstatus")
        w.append("<div class=\"day\">")
        for (h in 0 until 24) {
            w.append("<div class=\"hr\">")
            for (lv in 2 downTo 0) w.append("<label><input type=\"radio\" name=\"H$h\" value=\"$lv\"${if (v("H$h") == "$lv") " checked" else ""}><span class=\"dot h$lv\"></span></label>")
            w.append("<em>${"%02d".us(h)}</em></div>")
        }
        w.append("</div>")
        close()

        open("slogan", "Slogans", "Text that scrolls across the display.")
        w.append("<div class=\"blk\"><b>Placeholders</b><small>Tap a placeholder to insert it.</small><div class=\"chips\">")
        for ((t, d) in listOf("\$0" to "Time", "\$1" to "Inside temperature", "\$4" to "Humidity", "\$5" to "Sunrise", "\$6" to "Sunset", "\$8" to "Day length", "\$Z" to "Weekday"))
            w.append("<button type=\"button\" class=\"chip\" data-t=\"$t\"><b>$t</b>$d</button>")
        w.append("</div></div>")
        w.append("<div class=\"blk\"><label for=\"mainslogan\"><b>Main slogan</b></label><textarea id=\"mainslogan\" name=\"mainslogan\" maxlength=\"255\">${esc(v("mainslogan"))}</textarea><div class=\"cc\" id=\"mscnt\"></div></div>")
        w.append("<div class=\"blk\"><label for=\"guestslogan\"><b>Secondary slogan</b></label><small>Shown after the main slogan, as often as you set above.</small><textarea id=\"guestslogan\" name=\"guestslogan\" maxlength=\"255\">${esc(v("guestslogan"))}</textarea><div class=\"cc\" id=\"gscnt\"></div></div>")
        close()

        open("sensors", "Other sensors", "Where temperature, pressure, air quality and solar data come from.")
        group("Corrections for the inside sensor")
        num("Temperature", "Added to the reading. Use a negative number to subtract.", "tmpcor", "-20", "20", "0.1", "°C")
        num("Humidity", "Added to the reading.", "humcor", "-50", "50", "0.1", "%")
        close()

        open("p1", "P1 meter", "Reads a HomeWizard P1 meter on your network.")
        group("Month peak (capacity tariff)")
        num("Capacity tariff", "Euro per kW per year, without VAT.", "caprate", "0", "500", "0.01", "euro/kW/year")
        num("VAT", "Added on the capacity tariff, 6% for homes.", "capvat", "0", "30", "0.1", "%")
        sel("Yearly bill starts in", "The month your yearly bill period starts.", "capmonth",
            listOf("January", "February", "March", "April", "May", "June", "July", "August", "September", "October", "November", "December")
                .mapIndexed { i, m -> "${i + 1}" to m })
        row("Read the P1 meter", "Reads it again now, whatever the schedule says. Unsaved changes are saved first.", null)
        w.append("<button type=\"button\" class=\"btn pf\" data-w=\"p1\">Get it now</button>")
        end()
        close()

        open("infopage", "Info page", "What the temperature page on this clock shows, and in which colours.")
        sw("Sunrise and sunset times", "", "showsuntime")
        sw("Pressure", "", "addpressure")
        sw("Times of the minimum and maximum", "", "showtimeinhtml")
        w.append("<div class=\"row sub\" data-ifnot=\"minmaxenable\"><label class=\"lab\"><b>Minimum and maximum</b><small>Only used while 24 hour tracking is off.</small></label><div class=\"ctl\">")
        w.append("<span class=\"seg\"><label><input type=\"radio\" name=\"showabsminmax\" value=\"1\"${if (v("showabsminmax") == "1") " checked" else ""}><span>All time</span></label>")
        w.append("<label><input type=\"radio\" name=\"showabsminmax\" value=\"0\"${if (v("showabsminmax") != "1") " checked" else ""}><span>Today</span></label></span></div></div>")
        w.append("<div class=\"pal\">")
        listOf("Sunrise, sunset, pressure", "Temperature now", "Minimum", "Maximum", "Humidity, other sensors").forEachIndexed { i, t ->
            w.append("<label><input type=\"color\" name=\"hcolor${i + 1}\" value=\"${v("hcolor${i + 1}")}\"><span>${esc(t)}</span></label>")
        }
        w.append("</div>")
        close()

        open("system", "Updates & restart", "")
        sw("Install firmware updates automatically", "", "updateenable")
        sw("Check for an update on the next cycle", "One time only.", "updateforced")
        row("Restart the clock", "Unsaved changes are saved first.", null)
        w.append("<button type=\"button\" class=\"btn\" id=\"restart\">Restart</button>")
        end()
        w.append("<p class=\"foot\">Demo clock, made up on the phone.</p>")
        close()

        w.append("</form></body></html>")
        return w.toString()
    }
}
