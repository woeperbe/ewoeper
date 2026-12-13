package be.woeper.eclock

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import androidx.compose.runtime.rememberCoroutineScope

/** The device's own settings (its setup page) as native screens: a list of sections, then the fields of one section. */
@Composable
fun ClockSettingsScreen(m: ClockSettingsModel, deviceName: String, onClose: () -> Unit) {
    var openId by rememberSaveable { mutableStateOf<String?>(null) }
    var askClose by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val title = when (m.kind) { DeviceKind.CLOCK -> "Clock settings"; DeviceKind.SENSOR -> "Sensor settings"; DeviceKind.DUAL -> "Device settings" }
    fun tryClose() { if (m.changes.isEmpty()) onClose() else askClose = true }
    BackHandler { if (openId != null) openId = null else tryClose() }
    LaunchedEffect(m.toast) { if (m.toast != null) { delay(2500); m.toast = null } }

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.width(84.dp)) { if (openId != null) TextButton({ openId = null }) { Text("‹ Back") } }
                Text(m.page?.sections?.firstOrNull { it.id == openId }?.title ?: title, fontSize = 18.sp, fontWeight = FontWeight.SemiBold,
                    textAlign = TextAlign.Center, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                Box(Modifier.width(84.dp), contentAlignment = Alignment.CenterEnd) { TextButton({ tryClose() }) { Text("Close") } }
            }
            Box(Modifier.weight(1f)) {
                val p = m.page
                val section = p?.sections?.firstOrNull { it.id == openId }
                when {
                    p != null && section != null -> SectionView(m, section)
                    p != null -> SectionList(m, p, deviceName) { openId = it }
                    m.error != null -> ErrorView(m)
                    else -> Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                        CircularProgressIndicator()
                        Text("Reading the settings from the ${m.kind.word} ...", color = pal.soft, fontSize = 13.sp, modifier = Modifier.padding(top = 10.dp))
                    }
                }
            }
            if (m.changes.isNotEmpty()) SaveBar(m)
        }
        m.toast?.let {
            Box(Modifier.fillMaxWidth().padding(top = 54.dp), contentAlignment = Alignment.TopCenter) {
                Text(it, color = pal.bg, fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.clip(RoundedCornerShape(8.dp)).background(pal.text).padding(horizontal = 16.dp, vertical = 10.dp))
            }
        }
        if (m.restarting) Column(
            Modifier.fillMaxSize().background(pal.bg.copy(alpha = 0.95f)).clickable(enabled = true, onClick = {}),
            verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally
        ) {
            CircularProgressIndicator()
            Text("Restarting the ${m.kind.word}", fontSize = 20.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 12.dp))
            Text("It is back in about 15 seconds.", color = pal.soft)
        }
    }
    if (askClose) AlertDialog(
        onDismissRequest = { askClose = false },
        title = { Text("You have changes that are not saved.") },
        confirmButton = { TextButton({ askClose = false; scope.launch { if (m.save()) onClose() } }) { Text("Save and close") } },
        dismissButton = {
            Row {
                TextButton({ askClose = false }) { Text("Keep editing") }
                TextButton({ askClose = false; onClose() }) { Text("Discard changes", color = pal.bad) }
            }
        }
    )
}

@Composable
private fun SectionList(m: ClockSettingsModel, p: SettingsPage, deviceName: String, open: (String) -> Unit) {
    Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(deviceName, fontSize = 20.sp, fontWeight = FontWeight.Bold)
        Text("Changes are stored on the ${m.kind.word} itself, as on its own setup page.", color = pal.soft, fontSize = 13.sp)
        Spacer(Modifier.height(4.dp))
        p.sections.forEach { s ->
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(pal.track.copy(alpha = 0.45f)).clickable { open(s.id) }.padding(14.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(s.title, fontWeight = FontWeight.SemiBold)
                        if (m.changeCount(s) > 0) Box(Modifier.size(8.dp).clip(CircleShape).background(pal.accent))
                    }
                    if (s.lead.isNotEmpty()) Text(s.lead, color = pal.soft, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                Text("›", color = pal.soft, fontSize = 22.sp)
            }
        }
        TextButton({ if (m.changes.isEmpty()) m.start() }) { Text("Read the settings again") }
    }
}

@Composable
private fun ErrorView(m: ClockSettingsModel) {
    val uri = LocalUriHandler.current
    Column(Modifier.fillMaxSize().padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(m.error ?: "")
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Button({ m.start() }) { Text("Try again") }
            if (m.host != DemoClock.HOST) TextButton({ runCatching { uri.openUri("http://${m.host}/") } }) { Text("Open the ${m.kind.word}'s web page") }
        }
    }
}

/** The bar at the bottom while there are unsaved changes, like on the device's web page. */
@Composable
private fun SaveBar(m: ClockSettingsModel) {
    val n = m.changes.size
    val scope = rememberCoroutineScope()
    Row(
        Modifier.fillMaxWidth().background(pal.track).padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Box(Modifier.size(10.dp).clip(CircleShape).background(if (m.anyInvalid) pal.bad else pal.barNow))
        Text(if (m.anyInvalid) "A number is out of range" else "$n ${if (n == 1) "change" else "changes"} not saved", fontSize = 15.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
        TextButton({ m.discard() }) { Text("Discard") }
        Button({ scope.launch { m.save() } }, enabled = !m.anyInvalid && !m.saving) {
            if (m.saving) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp) else Text("Save")
        }
    }
}

// ---- One section of the setup page

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SectionView(m: ClockSettingsModel, section: SettingSection) {
    var lastArea by remember(section.id) {
        mutableStateOf(section.items.filterIsInstance<SettingItem.Field>().firstOrNull { it.field.kind is FieldKind.Area }?.field?.name)
    }
    // the items cut into blocks at each group title
    val blocks = remember(section) {
        val out = mutableListOf<Pair<String?, MutableList<SettingItem>>>()
        for (it in section.items) {
            if (it is SettingItem.Group) { out.add(Pair(it.title, mutableListOf())); continue }
            if (out.isEmpty()) out.add(Pair(null, mutableListOf()))
            out.last().second.add(it)
        }
        out.filter { it.second.isNotEmpty() }
    }
    fun dimmed(dep: String?, not: Boolean): Boolean {
        val d = dep ?: return false
        val v = m.draft[d] ?: return false                  // a switch that is not on this device: never dimmed
        return if (not) v == "1" else v != "1"
    }
    Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (section.lead.isNotEmpty()) Text(section.lead, color = pal.soft, fontSize = 14.sp)
        for ((title, items) in blocks) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (title != null) Text(title, color = pal.soft, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                Column(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(pal.track.copy(alpha = 0.45f)).padding(horizontal = 14.dp, vertical = 6.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    Spacer(Modifier.height(4.dp))
                    for (item in items) ItemRow(m, item, lastArea, { lastArea = it }, ::dimmed)
                    Spacer(Modifier.height(4.dp))
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ItemRow(m: ClockSettingsModel, item: SettingItem, lastArea: String?, setLast: (String) -> Unit, dimmed: (String?, Boolean) -> Boolean) {
    val uri = LocalUriHandler.current
    when (item) {
        is SettingItem.Group -> {}
        is SettingItem.Note -> Text(item.text, color = pal.soft, fontSize = 13.sp)
        is SettingItem.Field -> Box(Modifier.alpha(if (dimmed(item.dep, item.depNot)) 0.5f else 1f).padding(start = if (item.dep == null) 0.dp else 10.dp)) {
            FieldRow(m, item.field, lastArea, setLast)
        }
        is SettingItem.Hours -> HoursView(m, item.names)
        is SettingItem.Placeholders -> Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Placeholders", fontWeight = FontWeight.SemiBold)
            Text("Tap one to add it to the end of the slogan you last edited. The ${m.kind.word} fills in the live value.", color = pal.soft, fontSize = 13.sp)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                for ((token, label) in item.chips) {
                    Row(
                        Modifier.clip(CircleShape).border(BorderStroke(1.dp, pal.soft.copy(alpha = 0.6f)), CircleShape)
                            .clickable {
                                val n = lastArea ?: return@clickable
                                val k = m.page?.fields?.get(n)?.kind as? FieldKind.Area ?: return@clickable
                                val cur = m.draft[n] ?: ""
                                if (cur.length + token.length <= k.maxLen) m.draft[n] = cur + token
                            }.padding(horizontal = 10.dp, vertical = 5.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(token, color = pal.accent, fontSize = 13.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
                        Text(label, fontSize = 13.sp)
                    }
                }
            }
        }
        is SettingItem.Action -> Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) { LabelBlock(item.label, item.hint) }
                OutlinedButton({ m.fetchNow(item.what) }) { Text("Get it now") }
            }
            m.answers[item.what]?.let { Text(it, color = pal.soft, fontSize = 13.sp) }
        }
        is SettingItem.Restart -> {
            var ask by remember { mutableStateOf(false) }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) { LabelBlock(item.label, item.hint) }
                OutlinedButton({ ask = true }) { Text("Restart") }
            }
            if (ask) AlertDialog(
                onDismissRequest = { ask = false },
                text = { Text("Restart the ${m.kind.word} now? The display goes dark for about 15 seconds.") },
                confirmButton = { TextButton({ ask = false; m.restart() }) { Text("Restart") } },
                dismissButton = { TextButton({ ask = false }) { Text("Cancel") } }
            )
        }
        is SettingItem.Test -> Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) { LabelBlock(item.label, item.hint) }
            OutlinedButton({ m.test(item.path) }, enabled = !m.testing) { Text("Send test") }
        }
        is SettingItem.Link -> Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            LabelBlock(item.label, item.hint)
            if (m.host != DemoClock.HOST) TextButton({ runCatching { uri.openUri("http://${m.host}${item.path}") } }) { Text(item.title.ifEmpty { "Open on the ${m.kind.word}" }) }
            else Text("Only on a real device.", color = pal.soft, fontSize = 13.sp)
        }
    }
}

@Composable
private fun LabelBlock(label: String, hint: String) {
    Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
        Text(label)
        if (hint.isNotEmpty()) Text(hint, color = pal.soft, fontSize = 13.sp)
    }
}

@Composable
private fun Segmented(options: List<Pair<String, String>>, selected: String, onSelect: (String) -> Unit) {
    val shape = RoundedCornerShape(8.dp)
    Row(Modifier.fillMaxWidth().clip(shape).border(BorderStroke(1.dp, pal.soft.copy(alpha = 0.6f)), shape)) {
        options.forEach { (value, label) ->
            val on = value == selected
            Box(
                Modifier.weight(1f).background(if (on) pal.accent else Color.Transparent).clickable { onSelect(value) }.padding(vertical = 8.dp),
                contentAlignment = Alignment.Center
            ) { Text(label, color = if (on) (if (pal.dark) Color.Black else Color.White) else pal.text, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        }
    }
}

/** One setting. */
@Composable
private fun FieldRow(m: ClockSettingsModel, field: SettingField, lastArea: String?, setLast: (String) -> Unit) {
    val name = field.name
    val value = m.draft[name] ?: ""
    when (val k = field.kind) {
        FieldKind.Toggle -> Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) { LabelBlock(field.label, field.hint) }
            Switch(checked = value == "1", onCheckedChange = { m.draft[name] = if (it) "1" else "0" })
        }
        is FieldKind.Choice -> if (k.segmented) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                LabelBlock(field.label, field.hint)
                Segmented(k.options, value) { m.draft[name] = it }
            }
        } else {
            var open by remember { mutableStateOf(false) }
            val current = k.options.firstOrNull { it.first == value }?.second ?: value
            Box {
                Row(Modifier.fillMaxWidth().clickable { open = true }, verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) { LabelBlock(field.label, field.hint) }
                    Text("$current ▾", color = pal.accent, modifier = Modifier.padding(start = 8.dp))
                }
                if (k.options.size > 14) {                         // long lists (cities, animations) in a dialog of their own
                    if (open) AlertDialog(
                        onDismissRequest = { open = false },
                        title = { Text(field.label) },
                        text = {
                            LazyColumn(Modifier.heightIn(max = 420.dp)) {
                                items(k.options) { (v, label) ->
                                    Row(Modifier.fillMaxWidth().clickable { m.draft[name] = v; open = false }, verticalAlignment = Alignment.CenterVertically) {
                                        RadioButton(v == value, { m.draft[name] = v; open = false }); Text(label)
                                    }
                                }
                            }
                        },
                        confirmButton = { TextButton({ open = false }) { Text("Cancel") } }
                    )
                } else DropdownMenu(open, { open = false }) {
                    k.options.forEach { (v, label) -> DropdownMenuItem(text = { Text((if (v == value) "✓  " else "") + label) }, onClick = { m.draft[name] = v; open = false }) }
                }
            }
        }
        is FieldKind.Str -> {
            var reveal by remember { mutableStateOf(false) }
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                LabelBlock(field.label, field.hint)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value, { m.draft[name] = it.take(k.maxLen) }, singleLine = true, modifier = Modifier.weight(1f),
                        textStyle = if (k.mono) TextStyle(fontFamily = FontFamily.Monospace, fontSize = 15.sp) else TextStyle.Default,
                        visualTransformation = if (k.secure && !reveal) PasswordVisualTransformation() else VisualTransformation.None,
                        keyboardOptions = KeyboardOptions(keyboardType = if (k.decimal) KeyboardType.Decimal else if (k.secure) KeyboardType.Password else if (k.mono) KeyboardType.Ascii else KeyboardType.Text)
                    )
                    if (k.secure) TextButton({ reveal = !reveal }) { Text(if (reveal) "Hide" else "Show") }
                }
            }
        }
        is FieldKind.Area -> Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            LabelBlock(field.label, field.hint)
            OutlinedTextField(
                value, { m.draft[name] = it.take(k.maxLen); setLast(name) }, minLines = 3,
                modifier = Modifier.fillMaxWidth().onFocusChanged { if (it.isFocused) setLast(name) }
            )
            Text("${value.length} of ${k.maxLen}", color = pal.soft, fontSize = 12.sp, textAlign = TextAlign.End, modifier = Modifier.fillMaxWidth())
        }
        is FieldKind.Num -> {
            val bad = m.invalid(name)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                    Text(field.label)
                    val hint = field.hint.ifEmpty { rangeText(k.min, k.max) }       // the device's hints already give the range
                    if (hint.isNotEmpty()) Text(hint, color = if (bad) pal.bad else pal.soft, fontSize = 13.sp)
                }
                OutlinedTextField(
                    value, { m.draft[name] = it }, singleLine = true, isError = bad, modifier = Modifier.width(110.dp),
                    textStyle = TextStyle(textAlign = TextAlign.End),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal)
                )
                if (k.unit.isNotEmpty()) Text(k.unit, color = pal.soft, fontSize = 14.sp)
            }
        }
        FieldKind.Colour -> {
            var pick by remember { mutableStateOf(false) }
            Row(Modifier.fillMaxWidth().clickable { pick = true }, verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) { LabelBlock(field.label, field.hint) }
                Box(Modifier.size(34.dp).clip(CircleShape).background(parseHex(value)).border(BorderStroke(1.dp, pal.soft), CircleShape))
            }
            if (pick) ColorDialog(parseHex(value), { pick = false }) { m.draft[name] = it.toHex(); pick = false }
        }
    }
}

private fun rangeText(mn: Double?, mx: Double?): String {
    fun n(d: Double) = if (d == Math.rint(d)) d.toLong().toString() else d.toString()
    if (mn == null || mx == null) return ""
    return "${n(mn)} to ${n(mx)}."
}

@Composable
private fun ColorDialog(initial: Color, onDismiss: () -> Unit, onPick: (Color) -> Unit) {
    var r by remember { mutableStateOf(initial.red) }
    var g by remember { mutableStateOf(initial.green) }
    var b by remember { mutableStateOf(initial.blue) }
    var hex by remember { mutableStateOf(initial.toHex()) }
    val cur = Color(r, g, b)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Colour") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Box(Modifier.fillMaxWidth().height(40.dp).clip(RoundedCornerShape(6.dp)).background(cur).border(BorderStroke(1.dp, pal.soft), RoundedCornerShape(6.dp)))
                Text("Red"); Slider(r, { r = it; hex = Color(r, g, b).toHex() })
                Text("Green"); Slider(g, { g = it; hex = Color(r, g, b).toHex() })
                Text("Blue"); Slider(b, { b = it; hex = Color(r, g, b).toHex() })
                OutlinedTextField(hex, {
                    hex = it
                    val t = it.trim()
                    if (t.length == 7 && t.startsWith("#") && t.drop(1).all { c -> c.isDigit() || c.lowercaseChar() in 'a'..'f' }) {
                        val c = parseHex(t); r = c.red; g = c.green; b = c.blue
                    }
                }, singleLine = true, label = { Text("#rrggbb") })
            }
        },
        confirmButton = { TextButton({ onPick(cur) }) { Text("OK") } },
        dismissButton = { TextButton(onDismiss) { Text("Cancel") } }
    )
}

/** The brightness schedule: bright, dim or off for each hour. Tap an hour to go to the next level. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun HoursView(m: ClockSettingsModel, names: List<String>) {
    val p = pal
    fun colour(v: String) = if (v == "2") p.accent else if (v == "1") p.barNow.copy(alpha = 0.55f) else p.dotOff
    fun hour(n: String, i: Int) = n.drop(1).toIntOrNull() ?: i
    fun fill(f: (Int) -> String) { names.forEachIndexed { i, n -> m.draft[n] = f(hour(n, i)) } }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            for ((v, label) in listOf("2" to "Bright", "1" to "Dim", "0" to "Off")) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                Box(Modifier.size(12.dp).clip(CircleShape).background(colour(v))); Text(label, fontSize = 13.sp)
            }
        }
        names.chunked(6).forEach { rowNames ->
            Row(Modifier.fillMaxWidth()) {
                for (n in rowNames) {
                    val v = m.draft[n] ?: "2"
                    Column(
                        Modifier.weight(1f).clickable { m.draft[n] = if (v == "2") "1" else if (v == "1") "0" else "2" }.padding(vertical = 5.dp),
                        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        Box(Modifier.size(22.dp).clip(CircleShape).background(colour(v)).border(BorderStroke(1.5.dp, if (m.changed(n)) pal.text else Color.Transparent), CircleShape))
                        Text("%02d".us(hour(n, 0)), fontSize = 11.sp, color = pal.soft)
                    }
                }
                repeat(6 - rowNames.size) { Spacer(Modifier.weight(1f)) }
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton({ fill { "2" } }) { Text("Bright all day", fontSize = 13.sp) }
            OutlinedButton({ fill { h -> if (h >= 22 || h < 6) "1" else "2" } }) { Text("Dim 22 to 6", fontSize = 13.sp) }
            OutlinedButton({ fill { h -> if (h < 6) "0" else "2" } }) { Text("Off 0 to 6", fontSize = 13.sp) }
        }
    }
}
