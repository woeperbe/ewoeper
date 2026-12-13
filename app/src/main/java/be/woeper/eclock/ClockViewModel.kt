package be.woeper.eclock

import android.app.Application
import android.content.Context
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

/** A device in the list: typed in by hand (for example behind a firewall, where mDNS can't see it) or used before. */
data class SavedClock(
    val name: String,           // empty = not known yet; filled in from the device
    val address: String,
    val manual: Boolean,        // typed in by hand: the name you gave stays
    val model: String? = null,  // "eClock32", "eClock", "eSensor32" or "eSensorDual32", once known
    val kind: String? = null,   // DeviceKind raw value ("clock", "sensor", "dual"), once known
) {
    val title: String get() = name.ifEmpty { address }
}

class ClockViewModel(app: Application) : AndroidViewModel(app) {
    private val prefs = app.getSharedPreferences("eclock", Context.MODE_PRIVATE)
    private val api = ClockApi()
    private val sensorApi = SensorApi()
    val discovery = Discovery(app)

    private val _host = MutableStateFlow(prefs.getString("host", "") ?: "")
    val host: StateFlow<String> = _host
    private val _frame = MutableStateFlow<Frame?>(null)
    val frame: StateFlow<Frame?> = _frame
    private val _hist = MutableStateFlow<Hist?>(null)
    val hist: StateFlow<Hist?> = _hist
    private val _info = MutableStateFlow<Info?>(null)
    val info: StateFlow<Info?> = _info
    private val _peak = MutableStateFlow<Peak?>(null)
    val peak: StateFlow<Peak?> = _peak
    private val _blue = MutableStateFlow(prefs.getBoolean("blue", false))      // display colour of the clock (red or blue modules)
    val blue: StateFlow<Boolean> = _blue
    private val _colorMode = MutableStateFlow(prefs.getInt("colormode", 0))     // 0 = follow the clock, 1 = always orange, 2 = always blue
    val colorMode: StateFlow<Int> = _colorMode
    private val _seen = MutableStateFlow("not read yet")                       // what the clock said, shown in Settings
    val seen: StateFlow<String> = _seen
    /** The colour the display is drawn in. */
    val shownBlue: StateFlow<Boolean> = combine(_blue, _colorMode) { b, m -> if (m == 1) false else if (m == 2) true else b }
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)
    private val _hasPeak = MutableStateFlow(prefs.getBoolean("haspeak", false)) // the clock has the month peak page
    val hasPeak: StateFlow<Boolean> = _hasPeak
    private val _startPage = MutableStateFlow(prefs.getInt("start", 0))        // screen shown first: 0 = clock, 1 = month peak
    val startPage: StateFlow<Int> = _startPage
    private val _saved = MutableStateFlow(loadSaved())                         // my devices, shown in the switcher and in Settings
    val saved: StateFlow<List<SavedClock>> = _saved
    private val _model = MutableStateFlow("")                                  // "eClock32" or "eClock" for the clock on screen; empty = not known
    val model: StateFlow<String> = _model
    private val _showDemo = MutableStateFlow(prefs.getBoolean("showdemo", true)) // offer the built-in demo clock (on by default)
    val showDemo: StateFlow<Boolean> = _showDemo

    // eSensor32 and eSensorDual32
    private val _kind = MutableStateFlow<DeviceKind?>(null)                    // what is on screen; null while the app still asks the device
    val kind: StateFlow<DeviceKind?> = _kind
    private val _sensorLive = MutableStateFlow<SensorLive?>(null)
    val sensorLive: StateFlow<SensorLive?> = _sensorLive
    private val _dualLive = MutableStateFlow<DualLive?>(null)
    val dualLive: StateFlow<DualLive?> = _dualLive
    private val _dualHist = MutableStateFlow<DualHist?>(null)
    val dualHist: StateFlow<DualHist?> = _dualHist
    private val _home = MutableStateFlow<SensorHome?>(null)                    // name, firmware, sensor names and colours of a sensor
    val home: StateFlow<SensorHome?> = _home

    /** The settings of the device on screen, stored on the device itself (null = closed). */
    private val _settings = MutableStateFlow<ClockSettingsModel?>(null)
    val settings: StateFlow<ClockSettingsModel?> = _settings

    private var jobs = emptyList<Job>()

    init {
        if (_host.value.isNotEmpty()) connect(_host.value)
        viewModelScope.launch { discovery.found.collect { modelFromMdns(it) } }
    }

    /** The name shown in the top bar: the device's own name, else the saved one, else the product. */
    fun displayName(): String {
        val k = _kind.value
        val own = if (k == null || k == DeviceKind.CLOCK) _info.value?.name ?: "" else _home.value?.name ?: ""
        if (own.isNotEmpty()) return own
        return _saved.value.firstOrNull { it.address == _host.value }?.title
            ?: (if (_model.value.isEmpty()) (k?.product ?: "eClock") else _model.value)
    }

    /** "eClock32 2.5.6", "eSensor32 5.1.3"; empty while the firmware is not known. */
    fun versionText(): String {
        val k = _kind.value
        if (k == DeviceKind.SENSOR || k == DeviceKind.DUAL) {
            val h = _home.value ?: return ""
            if (h.version.isEmpty()) return ""
            return "${h.product.ifEmpty { k.product }} ${h.version}"
        }
        val v = _info.value?.version ?: return ""
        if (v.isEmpty()) return ""
        return "${_model.value.ifEmpty { "eClock" }} $v"
    }

    fun setColorMode(mode: Int) {
        prefs.edit().putInt("colormode", mode).apply()
        _colorMode.value = mode
    }

    private fun noteColour(blue: Boolean, source: String) {
        _blue.value = blue
        prefs.edit().putBoolean("blue", blue).apply()
        _seen.value = (if (blue) "blue" else "red / orange") + " ($source)"
    }

    fun setStartPage(page: Int) {
        prefs.edit().putInt("start", page).apply()
        _startPage.value = page
    }

    /** mDNS names tell the kind of device: eCLOCK32_xxxxxx is an eClock32, eCLOCK_xxxxxx an eClock, eSENSOR32_ and eSENDUAL_ the sensors. */
    private fun modelFromMdns(found: Map<String, String>) {
        for ((name, address) in found) {
            val k = DeviceKind.from(name)
            var list = _saved.value
            val i = list.indexOfFirst { it.address == address }
            if (i < 0) continue
            if (k != null && list[i].kind != k.raw) { list = list.toMutableList().also { it[i] = it[i].copy(kind = k.raw) }; _saved.value = list; saveList() }
            val m = ClockModel.from(name)
            if (m.isNotEmpty() && _saved.value[i].model != m) { _saved.value = _saved.value.toMutableList().also { it[i] = it[i].copy(model = m) }; saveList() }
        }
        _saved.value.firstOrNull { it.address == _host.value }?.model?.takeIf { it.isNotEmpty() && it != _model.value }?.let { _model.value = it }
    }

    private fun noteModel(m: String) {
        if (m.isEmpty()) return
        _model.value = m
        val i = _saved.value.indexOfFirst { it.address == _host.value }
        if (i >= 0 && _saved.value[i].model != m) { _saved.value = _saved.value.toMutableList().also { it[i] = it[i].copy(model = m) }; saveList() }
    }

    // ---- My devices

    private fun loadSaved(): List<SavedClock> = try {
        val a = JSONArray(prefs.getString("clocks", "[]"))
        List(a.length()) {
            val o = a.getJSONObject(it)
            SavedClock(o.optString("name"), o.optString("address"), o.optBoolean("manual"),
                if (o.has("model")) o.optString("model") else null, if (o.has("kind")) o.optString("kind") else null)
        }
    } catch (e: Exception) { emptyList() }

    private fun saveList() {
        val a = JSONArray()
        _saved.value.forEach {
            val o = JSONObject().put("name", it.name).put("address", it.address).put("manual", it.manual)
            it.model?.let { m -> o.put("model", m) }
            it.kind?.let { k -> o.put("kind", k) }
            a.put(o)
        }
        prefs.edit().putString("clocks", a.toString()).apply()
    }

    /** Add a device by hand (or rename one that is already in the list). */
    fun addClock(name: String, address: String) {
        val a = clean(address)
        if (a.isEmpty()) return
        val n = name.trim()
        val list = _saved.value
        val i = list.indexOfFirst { it.address == a }
        _saved.value = if (i < 0) list + SavedClock(n, a, true)
        else list.toMutableList().also { it[i] = it[i].copy(name = if (n.isNotEmpty()) n else it[i].name, manual = true) }
        saveList()
    }

    /** Hide or show the demo clock. Hiding it also takes it out of my devices, and leaves it if it is on screen. */
    fun setShowDemo(on: Boolean) {
        prefs.edit().putBoolean("showdemo", on).apply()
        _showDemo.value = on
        if (on) return
        removeClock(DemoClock.HOST)
        if (_host.value == DemoClock.HOST) connect(_saved.value.firstOrNull()?.address ?: "")    // no other device: back to Settings
    }

    fun removeClock(address: String) {
        _saved.value = _saved.value.filter { it.address != address }
        saveList()
    }

    /** A device that was used is remembered, so it stays in the switcher even when mDNS can't see it. */
    private fun remember(a: String, name: String = "") {
        if (a.isEmpty() || (a == DemoClock.HOST && !_showDemo.value)) return
        val list = _saved.value
        val i = list.indexOfFirst { it.address == a }
        if (i < 0) { _saved.value = list + SavedClock(name, a, false); saveList(); return }
        val c = list[i]
        val newName = when {
            !c.manual && name.isNotEmpty() && c.name != name -> name
            c.name.isEmpty() && name.isNotEmpty() -> name
            else -> c.name
        }
        if (newName != c.name) { _saved.value = list.toMutableList().also { it[i] = c.copy(name = newName) }; saveList() }
    }

    /** Go to the next (+1) or previous (-1) device of my list, round the end. */
    fun switchClock(step: Int) {
        val list = _saved.value
        if (list.size < 2) return
        val i = list.indexOfFirst { it.address == _host.value }.coerceAtLeast(0)
        connect(list[((i + step) % list.size + list.size) % list.size].address)
    }

    fun connect(address: String) {
        val h = clean(address)
        _settings.value = null
        remember(h)
        prefs.edit().putString("host", h).apply()
        val changed = h != _host.value
        _host.value = h
        stopJobs()
        _frame.value = null; _hist.value = null; _info.value = null; _peak.value = null
        _sensorLive.value = null; _dualLive.value = null; _dualHist.value = null; _home.value = null
        _model.value = _saved.value.firstOrNull { it.address == h }?.model ?: ""
        modelFromMdns(discovery.found.value)
        _kind.value = knownKind(h)
        if (changed) { _hasPeak.value = false; _blue.value = false; prefs.edit().putBoolean("haspeak", false).apply() }   // a new clock shows the peak page only once it proves it has one
        if (_kind.value == DeviceKind.SENSOR || _kind.value == DeviceKind.DUAL) _hasPeak.value = false
        startJobs()
    }

    /** What kind of device an address is, as far as the app knows without asking it: saved, from its mDNS name, or a saved eClock model. Null = ask the device. */
    private fun knownKind(h: String): DeviceKind? {
        if (h == DemoClock.HOST) return DeviceKind.CLOCK
        _saved.value.firstOrNull { it.address == h }?.let { s ->
            DeviceKind.fromRaw(s.kind)?.let { return it }
            if (!s.model.isNullOrEmpty()) return DeviceKind.from(s.model) ?: DeviceKind.CLOCK
        }
        discovery.found.value.entries.firstOrNull { it.value == h }?.key?.let { return DeviceKind.from(it) }
        return null
    }

    private fun noteKind(k: DeviceKind, h: String) {
        if (h != _host.value) return
        _kind.value = k
        if (k != DeviceKind.CLOCK) { _model.value = k.product; _hasPeak.value = false; _peak.value = null }
        val i = _saved.value.indexOfFirst { it.address == h }
        if (i >= 0) {
            var c = _saved.value[i]
            var changed = false
            if (c.kind != k.raw) { c = c.copy(kind = k.raw); changed = true }
            if (k != DeviceKind.CLOCK && c.model != k.product) { c = c.copy(model = k.product); changed = true }
            if (changed) { _saved.value = _saved.value.toMutableList().also { it[i] = c }; saveList() }
        }
    }

    /** Starts min / max over on a sensor (GET /reset). True = the device did it. */
    suspend fun resetMinMax(): Boolean {
        val h = _host.value
        if (h.isEmpty() || h == DemoClock.HOST) return false
        val ok = sensorApi.reset(h)
        if (ok) refreshInfo()
        return ok
    }

    /** Reads /json (clock) or / and /live (sensors) once now, for example right after the settings were changed. */
    fun refreshInfo() {
        val h = _host.value
        if (h.isEmpty() || h == DemoClock.HOST) return
        val k = _kind.value
        if (k == DeviceKind.SENSOR || k == DeviceKind.DUAL) {
            viewModelScope.launch {
                sensorApi.home(h)?.let { if (h == _host.value) { _home.value = it; remember(h, it.name) } }
                if (k == DeviceKind.SENSOR) sensorApi.live(h)?.let { if (h == _host.value) _sensorLive.value = it }
                if (k == DeviceKind.DUAL) sensorApi.liveDual(h)?.let { if (h == _host.value) _dualLive.value = it }
            }
            return
        }
        viewModelScope.launch {
            val i = api.info(h) ?: return@launch
            if (h != _host.value) return@launch
            _info.value = i
            remember(h, i.name)
            i.blue?.let { noteColour(it, "from /json") }
        }
    }

    // ---- The settings stored on the device (its /config page)

    fun openSettings() {
        val h = _host.value
        if (h.isEmpty()) return
        val m = ClockSettingsModel(h, _kind.value ?: DeviceKind.CLOCK, viewModelScope) { refreshInfo() }
        _settings.value = m
        m.start()
    }

    fun closeSettings() { _settings.value = null }

    /** The app stops reading when it goes to the background and picks up again on return (the last values stay on screen). */
    fun pause() = stopJobs()
    fun resume() { if (jobs.isEmpty()) startJobs() }

    private fun stopJobs() { jobs.forEach { it.cancel() }; jobs = emptyList() }

    /** The demo clock: everything made up on the phone, no network. */
    private fun startDemo() {
        _hasPeak.value = true
        noteColour(false, "demo clock")
        _model.value = "eClock32"
        remember(DemoClock.HOST, DemoClock.NAME)
        jobs = listOf(
            viewModelScope.launch { while (true) { _frame.value = DemoClock.frame(); delay(50) } },
            viewModelScope.launch { while (true) { _hist.value = DemoClock.hist(); delay(60_000) } },
            viewModelScope.launch { while (true) { _info.value = DemoClock.info(); delay(15_000) } },
            viewModelScope.launch { while (true) { _peak.value = DemoClock.peak(); delay(2_000) } },
        )
    }

    private fun startJobs() {
        val h = _host.value
        if (h.isEmpty()) return
        if (h == DemoClock.HOST) { startDemo(); return }
        val k = _kind.value
        if (k != null) { jobs = makeJobs(k, h); return }
        jobs = listOf(viewModelScope.launch {                        // a new address: ask what it is, then start reading it
            while (isActive) {
                val found = sensorApi.probe(h)
                if (found != null) {
                    if (!isActive || h != _host.value) return@launch
                    noteKind(found, h)
                    jobs = jobs + makeJobs(found, h)
                    return@launch
                }
                delay(5_000)
            }
        })
    }

    /** The readers for an eSensor32 or eSensorDual32: /live every 5 seconds, /hist and / every minute. */
    private fun sensorJobs(k: DeviceKind, h: String): List<Job> = listOf(
        viewModelScope.launch {
            while (true) {
                if (k == DeviceKind.DUAL) sensorApi.liveDual(h)?.let { _dualLive.value = it }
                else sensorApi.live(h)?.let { _sensorLive.value = it }
                delay(5_000)
            }
        },
        viewModelScope.launch {
            while (true) {
                if (k == DeviceKind.DUAL) sensorApi.histDual(h)?.let { _dualHist.value = it }
                else sensorApi.hist(h)?.let { _hist.value = it }
                delay(60_000)
            }
        },
        viewModelScope.launch {
            while (true) {
                sensorApi.home(h)?.let { x ->
                    _home.value = x
                    remember(h, x.name)
                    val pk = DeviceKind.from(x.product)
                    if (pk != null && pk != k) { noteKind(pk, h); stopJobs(); startJobs(); return@launch }
                }
                delay(60_000)
            }
        },
    )

    private fun makeJobs(k: DeviceKind, h: String): List<Job> {
        if (k != DeviceKind.CLOCK) return sensorJobs(k, h)
        return listOf(
            viewModelScope.launch { api.frames(h).collect { _frame.value = it } },
            viewModelScope.launch { while (true) { api.hist(h)?.let { _hist.value = it }; delay(60_000) } },
            viewModelScope.launch {
                while (true) {
                    api.info(h)?.let { i ->
                        _info.value = i
                        remember(h, i.name)
                        noteModel(i.model)                                                                          // the firmware's own word wins
                        if (i.blue != null) noteColour(i.blue, "from /json")                                       // newer firmware tells the colour itself
                        else api.ledBlue(h)?.let { b -> noteColour(b, "from the web page") } ?: run { _seen.value = "could not read it from the clock" }
                    }
                    delay(15_000)
                }
            },
            viewModelScope.launch { while (true) { if (_hasPeak.value) api.peak(h)?.let { _peak.value = it }; delay(10_000) } },
            viewModelScope.launch {
                while (true) {
                    api.hasPeak(h)?.let {
                        _hasPeak.value = it
                        if (!it) _peak.value = null                                                                // no P1 meter: the peak page goes away
                        prefs.edit().putBoolean("haspeak", it).apply()
                    }
                    delay(60_000)
                }
            }
        )
    }

    companion object {
        /** A host or IP only: no "http://", no trailing slash. */
        fun clean(address: String): String {
            var h = address.trim()
            if (h.startsWith("http://", ignoreCase = true)) h = h.substring(7)
            return h.trimEnd('/')
        }
    }
}
