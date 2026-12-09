package com.example.dotroutines

import android.Manifest
import android.app.AlarmManager
import android.app.Application
import android.app.NotificationManager
import android.app.TimePickerDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel

val Red = Color(0xFFD71921)

/* ---------------- State ---------------- */
class Vm(app: Application) : AndroidViewModel(app) {
    val routines = mutableStateListOf<Routine>().apply { addAll(Store.load(app)) }
    var editId by mutableStateOf<Long?>(null)
    var resumeTick by mutableIntStateOf(0)   // changes when you come back to the app (to re-check permissions)
    private val ctx get() = getApplication<Application>()

    private fun persist() { Store.save(ctx, routines.toList()); Engine.sync(ctx) }

    fun add() {
        val r = Routine(System.currentTimeMillis(), "New routine", true, Trigger("time", 8, 0, 127), emptyList())
        routines.add(r); editId = r.id; persist()
    }

    fun update(r: Routine) {
        val i = routines.indexOfFirst { it.id == r.id }
        if (i >= 0) { routines[i] = r; persist() }
    }

    fun delete(id: Long) { Engine.cancel(ctx, id); routines.removeAll { it.id == id }; editId = null; persist() }
}

class MainActivity : ComponentActivity() {
    private val vm by viewModels<Vm>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            DotTheme {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    Box(Modifier.systemBarsPadding()) { App(vm) }
                }
            }
        }
    }

    override fun onResume() { super.onResume(); vm.resumeTick++; Engine.sync(this) }
}

/* ---------------- Look ---------------- */
@Composable
fun DotTheme(content: @Composable () -> Unit) {
    val cs = if (isSystemInDarkTheme())
        darkColorScheme(primary = Color.White, onPrimary = Color.Black, background = Color.Black, onBackground = Color.White,
            surface = Color(0xFF1A1A1A), onSurface = Color.White, outline = Color(0xFF444444), onSurfaceVariant = Color(0xFF9A9A9A))
    else
        lightColorScheme(primary = Color.Black, onPrimary = Color.White, background = Color.White, onBackground = Color.Black,
            surface = Color(0xFFF0F0F0), onSurface = Color.Black, outline = Color(0xFFBDBDBD), onSurfaceVariant = Color(0xFF6B6B6B))
    MaterialTheme(colorScheme = cs, content = content)
}

fun Modifier.dotted(c: Color) = drawBehind {
    drawLine(c, Offset(0f, size.height), Offset(size.width, size.height), strokeWidth = 3.dp.toPx(),
        cap = StrokeCap.Round, pathEffect = PathEffect.dashPathEffect(floatArrayOf(0.1f, 8.dp.toPx())))
}

@Composable
fun Pill(text: String, active: Boolean = false, color: Color = Color.Unspecified, onClick: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    val line = if (active || color == Red) Red else cs.outline
    Box(Modifier.defaultMinSize(minHeight = 44.dp).clip(RoundedCornerShape(50))
        .border(1.5.dp, line, RoundedCornerShape(50)).clickable(onClick = onClick).padding(horizontal = 16.dp),
        contentAlignment = Alignment.Center) {
        Text(text, color = if (active || color == Red) Red else cs.onBackground, fontSize = 15.sp)
    }
}

@Composable
fun MenuRow(text: String, onClick: () -> Unit) {
    Text(text, fontSize = 17.sp, modifier = Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 14.dp))
}

@Composable
fun Heading(text: String) {
    Text(text, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp, fontWeight = FontWeight.Bold,
        modifier = Modifier.padding(top = 24.dp, bottom = 8.dp))
}

/* ---------------- Words ---------------- */
fun daysText(d: Int): String =
    if (d == 127) "every day" else if (d == 0) "never"
    else listOf("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun").filterIndexed { i, _ -> ((d shr i) and 1) == 1 }.joinToString(" ")

fun triggerLabel(t: Trigger): String = when (t.type) {
    "time" -> "At %02d:%02d, %s".format(t.hour, t.minute, daysText(t.days))
    "charge_on" -> "When the charger is connected"
    else -> "When the charger is disconnected"
}

fun onOff(v: Int) = if (v == 1) "on" else "off"
fun streamName(s: String) = when (s) {
    "ring" -> "Ringtone"; "notification" -> "Notification"; "alarm" -> "Alarm"; "system" -> "System"; else -> "Media"
}
fun timeoutText(s: Int) = if (s < 60) "$s s" else "${s / 60} min"

fun actionLabel(a: Action): String = when (a.type) {
    "dnd_on" -> "Turn Do Not Disturb on"
    "dnd_off" -> "Turn Do Not Disturb off"
    "ringer" -> "Sound mode: " + listOf("Silent", "Vibrate", "Normal")[a.value.coerceIn(0, 2)]
    "volume" -> "${streamName(a.text)} volume ${a.value}%"
    "brightness" -> "Brightness ${a.value}%"
    "auto_brightness" -> "Adaptive brightness ${onOff(a.value)}"
    "timeout" -> "Screen timeout ${timeoutText(a.value)}"
    "rotate" -> "Auto-rotate ${onOff(a.value)}"
    "torch" -> "Flashlight ${onOff(a.value)}"
    "app" -> "Open app: ${a.text.substringAfter('|')}"
    "url" -> "Open link: ${a.text}"
    "notify" -> "Show notification: ${a.text}"
    else -> a.type
}

/* ---------------- Screens ---------------- */
@Composable
fun App(vm: Vm) {
    val e = vm.routines.firstOrNull { it.id == vm.editId }
    BackHandler(e != null) { vm.editId = null }
    if (e == null) Home(vm) else Editor(vm, e)
}

@Composable
fun Home(vm: Vm) {
    val cs = MaterialTheme.colorScheme
    Box(Modifier.fillMaxSize().padding(horizontal = 20.dp)) {
        LazyColumn(contentPadding = PaddingValues(bottom = 110.dp)) {
            item {
                Text(buildAnnotatedString { append("Routines"); withStyle(SpanStyle(color = Red)) { append(".") } },
                    fontSize = 44.sp, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.ExtraBold,
                    modifier = Modifier.padding(top = 20.dp, bottom = 12.dp))
            }
            item { Setup(vm) }
            if (vm.routines.isEmpty()) item {
                Text("No routines yet. Tap New routine.", color = cs.onSurfaceVariant, modifier = Modifier.padding(40.dp))
            }
            items(vm.routines, key = { it.id }) { r ->
                Row(Modifier.fillMaxWidth().dotted(cs.outline).clickable { vm.editId = r.id }.padding(vertical = 16.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(r.name.ifBlank { "Untitled" }, fontSize = 18.sp, fontWeight = FontWeight.SemiBold,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(triggerLabel(r.trigger) + "  ·  " + r.actions.size + (if (r.actions.size == 1) " action" else " actions"),
                            color = cs.onSurfaceVariant, fontSize = 14.sp)
                    }
                    Switch(r.enabled, { vm.update(r.copy(enabled = it)) },
                        colors = SwitchDefaults.colors(checkedTrackColor = Red, checkedThumbColor = Color.White,
                            checkedBorderColor = Red))
                }
            }
        }
        Row(Modifier.align(Alignment.BottomEnd).padding(bottom = 24.dp).clip(RoundedCornerShape(50))
            .background(cs.onBackground).clickable { vm.add() }.padding(horizontal = 26.dp, vertical = 16.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(10.dp).clip(CircleShape).background(Red)); Spacer(Modifier.width(10.dp))
            Text("New routine", color = cs.background, fontWeight = FontWeight.SemiBold)
        }
    }
}

/** Shows what Android still needs you to allow, so the routines can really run. */
@Composable
fun Setup(vm: Vm) {
    val ctx = LocalContext.current
    val cs = MaterialTheme.colorScheme
    val tick = vm.resumeTick   // read it so the list refreshes when you come back from settings
    val askNotif = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { vm.resumeTick++ }
    val nm = ctx.getSystemService(NotificationManager::class.java)
    val am = ctx.getSystemService(AlarmManager::class.java)
    val pm = ctx.getSystemService(PowerManager::class.java)
    val needs = mutableListOf<Pair<String, () -> Unit>>()
    if (Build.VERSION.SDK_INT >= 33 &&
        ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
        needs.add("Allow notifications" to { askNotif.launch(Manifest.permission.POST_NOTIFICATIONS) })
    if (!nm.isNotificationPolicyAccessGranted)
        needs.add("Allow Do Not Disturb control" to { ctx.startActivity(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)) })
    if (Build.VERSION.SDK_INT >= 31 && !am.canScheduleExactAlarms())
        needs.add("Allow exact alarms" to {
            ctx.startActivity(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:${ctx.packageName}")))
        })
    if (!pm.isIgnoringBatteryOptimizations(ctx.packageName))
        needs.add("Run without battery limits" to { ctx.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) })
    if (!Settings.System.canWrite(ctx))
        needs.add("Allow changing brightness and screen settings" to {
            ctx.startActivity(Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:${ctx.packageName}")))
        })
    if (!Settings.canDrawOverlays(ctx))
        needs.add("Allow opening apps from routines" to {
            ctx.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${ctx.packageName}")))
        })
    if (needs.isEmpty() || tick < 0) return
    Column(Modifier.fillMaxWidth().padding(bottom = 8.dp).clip(RoundedCornerShape(20.dp)).background(cs.surface)
        .border(1.5.dp, cs.outline, RoundedCornerShape(20.dp)).padding(16.dp)) {
        Text("Setup needed", fontWeight = FontWeight.Bold)
        needs.forEach { (t, go) ->
            Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(t, Modifier.weight(1f), fontSize = 15.sp)
                Pill("Open") { go() }
            }
        }
    }
}

@Composable
fun Editor(vm: Vm, r: Routine) {
    val ctx = LocalContext.current
    val cs = MaterialTheme.colorScheme
    var addOpen by remember { mutableStateOf(false) }
    var param by remember { mutableStateOf<String?>(null) }
    var confirmDel by remember { mutableStateOf(false) }
    fun add(a: Action) { vm.update(r.copy(actions = r.actions + a)); addOpen = false; param = null }

    Column(Modifier.fillMaxSize().padding(horizontal = 20.dp).verticalScroll(rememberScrollState())) {
        Row(Modifier.fillMaxWidth().padding(vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Pill("Back") { vm.editId = null }
            Spacer(Modifier.weight(1f))
            Pill("Test") { Engine.run(ctx, r) }
            Spacer(Modifier.width(8.dp))
            Pill("Delete", color = Red) { confirmDel = true }
        }
        BasicTextField(r.name, { vm.update(r.copy(name = it)) }, Modifier.fillMaxWidth().padding(vertical = 8.dp),
            textStyle = TextStyle(fontSize = 28.sp, fontWeight = FontWeight.Bold, color = cs.onBackground),
            singleLine = true, cursorBrush = SolidColor(Red))

        Heading("IF")
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("time" to "At a time", "charge_on" to "Charger connected", "charge_off" to "Charger disconnected")
                .forEach { (k, label) -> Pill(label, r.trigger.type == k) { vm.update(r.copy(trigger = r.trigger.copy(type = k))) } }
        }
        if (r.trigger.type == "time") {
            Spacer(Modifier.height(14.dp))
            Pill("%02d:%02d".format(r.trigger.hour, r.trigger.minute)) {
                TimePickerDialog(ctx, { _, h, m -> vm.update(r.copy(trigger = r.trigger.copy(hour = h, minute = m))) },
                    r.trigger.hour, r.trigger.minute, true).show()
            }
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf("M", "T", "W", "T", "F", "S", "S").forEachIndexed { i, d ->
                    val on = ((r.trigger.days shr i) and 1) == 1
                    Box(Modifier.size(38.dp).clip(CircleShape).background(if (on) Red else Color.Transparent)
                        .border(1.5.dp, if (on) Red else cs.outline, CircleShape)
                        .clickable { vm.update(r.copy(trigger = r.trigger.copy(days = r.trigger.days xor (1 shl i)))) },
                        contentAlignment = Alignment.Center) {
                        Text(d, color = if (on) Color.White else cs.onBackground, fontSize = 14.sp)
                    }
                }
            }
        }

        Heading("THEN")
        r.actions.forEachIndexed { i, a ->
            Row(Modifier.fillMaxWidth().dotted(cs.outline).padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(actionLabel(a), Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis)
                Pill("Remove") { vm.update(r.copy(actions = r.actions.filterIndexed { j, _ -> j != i })) }
            }
        }
        Spacer(Modifier.height(14.dp))
        Pill("Add action") { addOpen = true }
        Spacer(Modifier.height(40.dp))
    }

    if (addOpen) AlertDialog(
        onDismissRequest = { addOpen = false }, title = { Text("Add action") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                MenuRow("Do Not Disturb on") { add(Action("dnd_on")) }
                MenuRow("Do Not Disturb off") { add(Action("dnd_off")) }
                MenuRow("Sound mode") { addOpen = false; param = "ringer" }
                MenuRow("Volume") { addOpen = false; param = "volume" }
                MenuRow("Brightness") { addOpen = false; param = "brightness" }
                MenuRow("Adaptive brightness on") { add(Action("auto_brightness", 1)) }
                MenuRow("Adaptive brightness off") { add(Action("auto_brightness", 0)) }
                MenuRow("Screen timeout") { addOpen = false; param = "timeout" }
                MenuRow("Auto-rotate on") { add(Action("rotate", 1)) }
                MenuRow("Auto-rotate off") { add(Action("rotate", 0)) }
                MenuRow("Flashlight on") { add(Action("torch", 1)) }
                MenuRow("Flashlight off") { add(Action("torch", 0)) }
                MenuRow("Open app") { addOpen = false; param = "app" }
                MenuRow("Open link") { addOpen = false; param = "url" }
                MenuRow("Show notification") { addOpen = false; param = "notify" }
            }
        },
        confirmButton = {}, dismissButton = { TextButton({ addOpen = false }) { Text("Cancel") } })
    param?.let { k -> ParamDialog(k, { add(it) }) { param = null } }
    if (confirmDel) AlertDialog(
        onDismissRequest = { confirmDel = false }, text = { Text("Delete this routine?") },
        confirmButton = { TextButton({ confirmDel = false; vm.delete(r.id) }) { Text("Delete") } },
        dismissButton = { TextButton({ confirmDel = false }) { Text("Cancel") } })
}

@Composable
fun ParamDialog(kind: String, onAdd: (Action) -> Unit, onCancel: () -> Unit) {
    val ctx = LocalContext.current
    val cs = MaterialTheme.colorScheme
    var stage by remember { mutableStateOf(kind) }   // "volume" first asks which sound, then for the level
    var stream by remember { mutableStateOf("music") }
    var level by remember { mutableFloatStateOf(50f) }
    var text by remember { mutableStateOf("") }
    val apps = remember(kind) {
        if (kind != "app") emptyList() else {
            val pm = ctx.packageManager
            pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
                .map { it.activityInfo.packageName to it.loadLabel(pm).toString() }
                .distinctBy { it.first }.sortedBy { it.second.lowercase() }
        }
    }
    val title = when (stage) {
        "ringer" -> "Sound mode"; "volume" -> "Volume of..."; "level" -> streamName(stream) + " volume"
        "brightness" -> "Brightness"; "timeout" -> "Screen timeout"; "app" -> "Open app"; "url" -> "Open link"
        else -> "Notification text"
    }
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text(title) },
        text = {
            Column(Modifier.heightIn(max = 380.dp).verticalScroll(rememberScrollState())) {
                when (stage) {
                    "ringer" -> listOf("Silent", "Vibrate", "Normal").forEachIndexed { i, n -> MenuRow(n) { onAdd(Action("ringer", i)) } }
                    "volume" -> listOf("music", "ring", "notification", "alarm", "system").forEach { s ->
                        MenuRow(streamName(s)) { stream = s; stage = "level" }
                    }
                    "level", "brightness" -> {
                        Text("${level.toInt()}%")
                        Slider(level, { level = it }, valueRange = 0f..100f,
                            colors = SliderDefaults.colors(thumbColor = Red, activeTrackColor = cs.onBackground, inactiveTrackColor = cs.outline))
                    }
                    "timeout" -> listOf(15, 30, 60, 120, 300, 600).forEach { s -> MenuRow(timeoutText(s)) { onAdd(Action("timeout", s)) } }
                    "app" -> apps.forEach { (pkg, label) -> MenuRow(label) { onAdd(Action("app", 0, "$pkg|$label")) } }
                    "url" -> OutlinedTextField(text, { text = it }, singleLine = true, label = { Text("https://...") })
                    else -> OutlinedTextField(text, { text = it }, singleLine = true)
                }
            }
        },
        confirmButton = {
            when (stage) {
                "level" -> TextButton({ onAdd(Action("volume", level.toInt(), stream)) }) { Text("Add") }
                "brightness" -> TextButton({ onAdd(Action("brightness", level.toInt())) }) { Text("Add") }
                "url" -> TextButton({ onAdd(Action("url", 0, text.trim())) }) { Text("Add") }
                "notify" -> TextButton({ onAdd(Action("notify", 0, text.trim())) }) { Text("Add") }
                else -> {}
            }
        },
        dismissButton = { TextButton(onCancel) { Text("Cancel") } })
}