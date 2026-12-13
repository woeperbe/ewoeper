package be.woeper.eclock

import android.content.ComponentName
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.foundation.Canvas
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Info
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Like the iOS app: read the clock only while the app is on screen, and look for clocks only then too.
        val model = ViewModelProvider(this)[ClockViewModel::class.java]
        lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) { model.resume(); model.discovery.start() }
            override fun onStop(owner: LifecycleOwner) { model.pause(); model.discovery.stop() }
        })
        setContent {
            val dark = isSystemInDarkTheme()                    // follows the phone: dark or light
            val p = if (dark) DarkPal else LightPal
            val scheme = if (dark) darkColorScheme(primary = p.accent, background = p.bg, surface = p.bg, onBackground = p.text, onSurface = p.text)
                else lightColorScheme(primary = p.accent, onPrimary = Color.White, background = p.bg, surface = p.bg, onBackground = p.text, onSurface = p.text)
            SideEffect {                                        // dark icons in the status and navigation bar on a light background
                val c = WindowCompat.getInsetsController(window, window.decorView)
                c.isAppearanceLightStatusBars = !dark
                c.isAppearanceLightNavigationBars = !dark
            }
            CompositionLocalProvider(LocalPal provides p) {
                MaterialTheme(colorScheme = scheme) {
                    Surface(Modifier.fillMaxSize(), color = p.bg, contentColor = p.text) {
                        val vm: ClockViewModel = viewModel()
                        val host by vm.host.collectAsState()
                        var settings by remember { mutableStateOf(false) }
                        val cfg by vm.settings.collectAsState()
                        var status by rememberSaveable { mutableStateOf(false) }
                        val kindNow by vm.kind.collectAsState()
                        Column(Modifier.fillMaxSize().statusBarsPadding()) {
                            val c = cfg
                            if (c != null) ClockSettingsScreen(c, vm.displayName()) { vm.closeSettings() }
                            else if (status && host.isNotEmpty()) DeviceStatusScreen(host, vm.displayName(), kindNow ?: DeviceKind.CLOCK) { status = false }
                            else if (host.isEmpty() || settings) SettingsScreen(vm, canClose = host.isNotEmpty()) { settings = false }
                            else Pages(vm, openStatus = { status = true }) { settings = true }
                        }
                    }
                }
            }
        }
    }
}

/** Settings: the address of the clock, my clocks, the screen to show first, the dot colour and the app icon. */
@Composable
fun SettingsScreen(vm: ClockViewModel, canClose: Boolean, onClose: () -> Unit) {
    val found by vm.discovery.found.collectAsState()
    val saved by vm.saved.collectAsState()
    val host by vm.host.collectAsState()
    val hasPeak by vm.hasPeak.collectAsState()
    val kind by vm.kind.collectAsState()
    val model by vm.model.collectAsState()
    val showDemo by vm.showDemo.collectAsState()
    var demo by remember { mutableStateOf(showDemo) }
    val start by vm.startPage.collectAsState()
    var address by remember { mutableStateOf(host) }
    var first by remember { mutableIntStateOf(start) }
    var newName by remember { mutableStateOf("") }
    var newAddress by remember { mutableStateOf("") }
    val seen by vm.seen.collectAsState()
    val mode0 by vm.colorMode.collectAsState()
    var mode by remember { mutableIntStateOf(mode0) }
    val ctx = LocalContext.current
    val blueAlias = ComponentName(ctx, "be.woeper.eclock.IconBlue")
    val orangeAlias = ComponentName(ctx, "be.woeper.eclock.IconOrange")
    var iconBlue by remember { mutableStateOf(ctx.packageManager.getComponentEnabledSetting(blueAlias) == PackageManager.COMPONENT_ENABLED_STATE_ENABLED) }
    if (canClose) BackHandler { onClose() }
    Column(Modifier.padding(20.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Settings", fontSize = 28.sp, fontWeight = FontWeight.Bold)
        Text("Address of the clock or sensor", fontWeight = FontWeight.SemiBold)
        OutlinedTextField(address, { address = it }, singleLine = true, label = { Text("For example 192.168.1.137") }, modifier = Modifier.fillMaxWidth())
        if (saved.isNotEmpty()) {
            Text("My devices (tap to use)", fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 4.dp))
            saved.forEach { c ->
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f).clickable { address = c.address }.padding(vertical = 8.dp)) {
                        Text(c.title, fontSize = 17.sp)
                        if (!c.model.isNullOrEmpty() && c.address != DemoClock.HOST) Text("${c.model}, ${c.address}", color = pal.soft, fontSize = 12.sp)
                    }
                    if (c.address == address.trim()) Icon(Icons.Filled.Check, contentDescription = "Selected", tint = pal.accent)
                    IconButton({ vm.removeClock(c.address) }) { Icon(Icons.Filled.Delete, contentDescription = "Remove", tint = pal.bad) }
                }
            }
        }
        Text("Add a device by address", fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 4.dp))
        Text("For an eClock32, eSensor32 or eSensorDual32 that is not found automatically, for example behind a firewall or on another network. The app finds out by itself what it is.", color = pal.soft, fontSize = 13.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(newName, { newName = it }, singleLine = true, label = { Text("Name (optional)") }, modifier = Modifier.weight(1f))
            OutlinedTextField(newAddress, { newAddress = it }, singleLine = true, label = { Text("IP address") }, modifier = Modifier.weight(1f))
        }
        OutlinedButton({
            vm.addClock(newName, newAddress)
            address = ClockViewModel.clean(newAddress)
            newName = ""; newAddress = ""
        }, enabled = newAddress.isNotBlank()) { Text("Add to my devices") }
        Text("Clocks and sensors found on your network (tap to use):", color = pal.soft, modifier = Modifier.padding(top = 4.dp))
        if (found.isEmpty()) Text("Searching...", color = pal.soft)
        if (demo) Row(Modifier.fillMaxWidth().clickable { address = DemoClock.HOST }.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(DemoClock.NAME, fontSize = 17.sp)
            Text("  no clock needed", color = pal.soft, fontSize = 13.sp, modifier = Modifier.weight(1f))
            if (address.trim() == DemoClock.HOST) Icon(Icons.Filled.Check, contentDescription = "Selected", tint = pal.accent)
        }
        found.toSortedMap().entries.forEach { (name, addr) ->
            Text(name, fontSize = 17.sp, modifier = Modifier.fillMaxWidth().clickable { address = addr }.padding(vertical = 8.dp))
        }
        Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Show demo clock", fontWeight = FontWeight.SemiBold)
                Text("Offer the built-in demo clock in the lists.", color = pal.soft, fontSize = 13.sp)
            }
            Switch(demo, {
                demo = it
                if (!it && address.trim() == DemoClock.HOST) address = saved.firstOrNull { c -> c.address != DemoClock.HOST }?.address ?: ""
            })
        }
        if (hasPeak && (kind == null || kind == DeviceKind.CLOCK)) {                                          // the choice only exists on a clock with a P1 meter
            Text("Show first", fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 4.dp))
            Row(Modifier.fillMaxWidth().clickable { first = 0 }, verticalAlignment = Alignment.CenterVertically) {
                RadioButton(first == 0, { first = 0 }); Text("The clock")
            }
            Row(Modifier.fillMaxWidth().clickable { first = 1 }, verticalAlignment = Alignment.CenterVertically) {
                RadioButton(first == 1, { first = 1 }); Text("Month peak")
            }
        } else if (host.isNotEmpty() && kind == DeviceKind.CLOCK) {
            Text("This clock has no P1 meter, so the app shows only the clock (no month peak screen).", color = pal.soft, fontSize = 13.sp, modifier = Modifier.padding(top = 4.dp))
        }
        Text("Dots of the clock display in the app", fontWeight = FontWeight.SemiBold)
        listOf("Follow the clock", "Always orange", "Always blue").forEachIndexed { i, name ->
            Row(Modifier.fillMaxWidth().clickable { mode = i }, verticalAlignment = Alignment.CenterVertically) {
                RadioButton(mode == i, { mode = i }); Text(name)
            }
        }
        Text("The clock says: $seen", color = pal.soft, fontSize = 13.sp)
        Text("App icon", fontWeight = FontWeight.SemiBold)
        Row(Modifier.fillMaxWidth().clickable { iconBlue = false }, verticalAlignment = Alignment.CenterVertically) {
            RadioButton(!iconBlue, { iconBlue = false }); Text("Orange dots")
        }
        Row(Modifier.fillMaxWidth().clickable { iconBlue = true }, verticalAlignment = Alignment.CenterVertically) {
            RadioButton(iconBlue, { iconBlue = true }); Text("Blue dots")
        }
        Text("The icon on your home screen changes after a few seconds. Some launchers need a moment or a restart of the launcher.", color = pal.soft, fontSize = 13.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Button({
                val pm = ctx.packageManager
                val want = if (iconBlue) blueAlias else orangeAlias
                val other = if (iconBlue) orangeAlias else blueAlias
                if (pm.getComponentEnabledSetting(want) != PackageManager.COMPONENT_ENABLED_STATE_ENABLED) {
                    pm.setComponentEnabledSetting(want, PackageManager.COMPONENT_ENABLED_STATE_ENABLED, PackageManager.DONT_KILL_APP)
                    pm.setComponentEnabledSetting(other, PackageManager.COMPONENT_ENABLED_STATE_DISABLED, PackageManager.DONT_KILL_APP)
                }
                vm.setShowDemo(demo)
                vm.setStartPage(first)
                vm.setColorMode(mode)
                if (ClockViewModel.clean(address).isNotEmpty() && ClockViewModel.clean(address) != host) vm.connect(address)
                onClose()
            }, enabled = address.isNotBlank()) { Text("Save") }
            if (canClose) TextButton({ onClose() }) { Text("Cancel") }
        }
    }
}

/** The clock screen and, when the clock has a P1 meter, the month peak screen. Swipe left and right, or tap the names. */
@Composable
fun Pages(vm: ClockViewModel, openStatus: () -> Unit, openSettings: () -> Unit) {
    val hasPeak by vm.hasPeak.collectAsState()
    val start by vm.startPage.collectAsState()
    val kind by vm.kind.collectAsState()
    val host by vm.host.collectAsState()
    val count = if (hasPeak && kind == DeviceKind.CLOCK) 2 else 1
    val countState = rememberUpdatedState(count)
    val pager = rememberPagerState(initialPage = start.coerceIn(0, count - 1)) { countState.value }
    val scope = rememberCoroutineScope()
    LaunchedEffect(count) { if (pager.currentPage >= count) pager.scrollToPage(count - 1) }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 8.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            ClockSwitcher(vm, Modifier.weight(1f))
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(openStatus) { Icon(Icons.Filled.Info, contentDescription = if (kind == null || kind == DeviceKind.CLOCK) "Clock status" else "Sensor status", tint = pal.text) }
                if (kind != null) IconButton({ vm.openSettings() }) {
                    val c = pal.text
                    Canvas(Modifier.size(24.dp)) {                      // the "sliders" icon
                        val w = size.width
                        val st = Stroke(width = w * 0.09f, cap = StrokeCap.Round)
                        for ((y, kx) in listOf(0.22f to 0.35f, 0.5f to 0.68f, 0.78f to 0.45f)) {
                            drawLine(c, Offset(w * 0.1f, w * y), Offset(w * 0.9f, w * y), strokeWidth = st.width, cap = StrokeCap.Round)
                            drawCircle(c, w * 0.11f, Offset(w * kx, w * y))
                        }
                    }
                }
                IconButton(openSettings) { Icon(Icons.Filled.Settings, contentDescription = "Settings", tint = pal.accent) }
            }
        }
        if (kind == null) Column(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
            CircularProgressIndicator()
            Text("Connecting to $host ...", color = pal.soft, fontSize = 13.sp, modifier = Modifier.padding(top = 10.dp))
        } else if (kind == DeviceKind.SENSOR) Box(Modifier.weight(1f).fillMaxWidth()) { SensorScreen(vm) }
        else if (kind == DeviceKind.DUAL) Box(Modifier.weight(1f).fillMaxWidth()) { DualScreen(vm) }
        else {
        if (count > 1) {
            Row(Modifier.padding(horizontal = 8.dp)) {
                listOf("Clock", "Month peak").forEachIndexed { i, name ->
                    TextButton({ scope.launch { pager.animateScrollToPage(i) } }) {
                        Text(name, color = if (pager.currentPage == i) pal.accent else pal.soft, fontWeight = if (pager.currentPage == i) FontWeight.Bold else FontWeight.Normal)
                    }
                }
            }
        }
        HorizontalPager(pager, Modifier.weight(1f).fillMaxWidth(), beyondViewportPageCount = 1) { page ->
            if (page == 0) ClockPage(vm) else PeakScreen(vm)
        }
        if (count > 1) Row(Modifier.fillMaxWidth().padding(8.dp), horizontalArrangement = Arrangement.Center) {
            for (i in 0 until count) Box(Modifier.padding(4.dp).size(8.dp).clip(CircleShape).background(if (pager.currentPage == i) pal.accent else pal.dotOff))
        }
        }
    }
}

@Composable
fun ClockPage(vm: ClockViewModel) {
    val saved by vm.saved.collectAsState()
    val frame by vm.frame.collectAsState()
    val hist by vm.hist.collectAsState()
    val info by vm.info.collectAsState()
    val blue by vm.shownBlue.collectAsState()
    Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        if (frame == null) Text("Waiting for the clock ...", color = pal.soft, fontSize = 13.sp)
        Box(Modifier.swipeToSwitch(vm)) { DisplayPanel(frame, blue) }
        if (saved.size > 1) Text("Swipe the display to go to your next clock", color = pal.soft, fontSize = 12.sp)
        info?.let {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Column {
                    Text("${it.temp} °C", fontSize = 34.sp, fontWeight = FontWeight.Bold)
                    Text("${it.hum} % humidity", color = pal.soft)
                }
            }
        }
        Text("Last 24 hours", fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
        HistChart(hist)
        ChartLegend()
        info?.let {
            val cur = it.temp.toFloatOrNull()
            if (it.track24) {                                   // 24 hour tracking on: today and all time
                RangeRow("Today", it.min.toFloatOrNull(), it.max.toFloatOrNull(), cur)
                if (it.absMin.isNotBlank()) RangeRow("All time", it.absMin.toFloatOrNull(), it.absMax.toFloatOrNull(), cur)
            } else if (it.showAbs && it.absMin.isNotBlank()) RangeRow("All time", it.absMin.toFloatOrNull(), it.absMax.toFloatOrNull(), cur)
            else RangeRow("Today", it.min.toFloatOrNull(), it.max.toFloatOrNull(), cur)
        }
    }
}

/** The name of the clock in the top bar is a menu: tap it to jump to another clock.
 *  Lists my clocks (typed in or used before) and the clocks found on the network right now. */
@Composable
fun ClockSwitcher(vm: ClockViewModel, modifier: Modifier = Modifier) {
    val host by vm.host.collectAsState()
    val saved by vm.saved.collectAsState()
    val info by vm.info.collectAsState()
    val home by vm.home.collectAsState()
    val kind by vm.kind.collectAsState()
    val model by vm.model.collectAsState()
    var open by remember { mutableStateOf(false) }
    val title = remember(host, info, home, kind, model, saved) { vm.displayName() }
    val version = remember(host, info, home, kind, model) { vm.versionText() }
    // only the devices set up under Settings, taken when the menu opens: nothing in it changes while it is open
    val menuSaved = remember(open) { saved }
    Box(modifier) {
        Column(Modifier.fillMaxWidth().clickable { open = true }.padding(vertical = 4.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("▾", color = pal.accent, fontSize = 20.sp, modifier = Modifier.padding(end = 8.dp))
                Text(title, fontSize = 22.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            }
            if (version.isNotEmpty()) Text(version, color = pal.soft, fontSize = 13.sp)
        }
        DropdownMenu(open, { open = false }) {
            menuSaved.forEach { c ->
                DropdownMenuItem(
                    text = { Text(c.title) },
                    trailingIcon = { if (c.address == host) Text("✓", color = pal.accent, fontSize = 18.sp) },     // the selected one, on the right
                    onClick = { open = false; vm.connect(c.address) }
                )
            }
        }
    }
}
