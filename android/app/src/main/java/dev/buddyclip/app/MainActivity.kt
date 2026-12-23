@file:OptIn(ExperimentalMaterial3Api::class)

package dev.buddyclip.app

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.text.format.DateUtils
import android.util.Size
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    private lateinit var nearby: Nearby
    private var sentThisVisit = false
    private var note by mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        nearby = Nearby(applicationContext)
        BuddyClipSyncService.start(this)
        openCode(intent)
        setContent {
            BuddyTheme {
                App(note, { note = it }, sendClipboard = { SyncRepository.sendClipboard(this, onlyIfNew = false).let { if (it !is Sent.Sending) note = it.message() } }, feel = { nearby.start() })
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        openCode(intent)
    }

    private fun openCode(intent: Intent?) {
        val link = intent?.dataString ?: return
        if (link.startsWith("buddyclip://pair?")) note = pair(link)
    }

    override fun onStart() {
        super.onStart()
        sentThisVisit = false
        nearby.start()
        BuddyClipSyncService.onScreen.value = true
    }

    override fun onStop() {
        nearby.stop()
        BuddyClipSyncService.onScreen.value = false
        super.onStop()
    }

    /** Android lets an app read the clipboard only while it is in front. */
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus || sentThisVisit) return
        sentThisVisit = true
        val c = SyncRepository.config.value
        if (c.isPaired && c.autoSyncOnOpen) {
            val sent = SyncRepository.sendClipboard(this, onlyIfNew = true)
            if (sent is Sent.To) note = sent.message()
        }
    }
}

private fun pair(code: String): String {
    val a = SyncRepository.pair(code)
    return if (a.ok) "Connected to ${a.name}" else "That isn't a BuddyClip code"
}

private enum class Sheet { Settings, Code }

@Composable
private fun App(note: String?, say: (String?) -> Unit, sendClipboard: () -> Unit, feel: () -> Unit) {
    val config by SyncRepository.config.collectAsState()
    val hand = rememberBeamHand()
    var sheet by rememberSaveable { mutableStateOf<Sheet?>(null) }
    var scanning by rememberSaveable { mutableStateOf(false) }
    val context = LocalContext.current

    val camera = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        if (it) scanning = true else say("Allow the camera to scan a code")
    }
    val scan = {
        if (granted(context, Manifest.permission.CAMERA)) scanning = true else camera.launch(Manifest.permission.CAMERA)
    }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { feel() }
    LaunchedEffect(config.isPaired) {
        if (!config.isPaired) return@LaunchedEffect
        val wanted = buildList {
            addAll(Nearby.permissions)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) add(Manifest.permission.POST_NOTIFICATIONS)
        }.filterNot { granted(context, it) }
        if (wanted.isEmpty()) feel() else ask.launch(wanted.toTypedArray())
    }
    LaunchedEffect(hand.message) {
        hand.message?.let(say)
        hand.message = null
    }
    LaunchedEffect(note) {
        if (note != null) {
            delay(2_600)
            say(null)
        }
    }

    Box(Modifier.fillMaxSize().background(Look.colors.background)) {
        Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
            Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 6.dp).height(56.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Words("BuddyClip", style = Type.Page, lines = 1)
                if (config.isPaired) Machine(hand)
                Spacer(Modifier.weight(1f))
                if (config.isPaired) IconAction(Glyph.Settings, "Settings") { sheet = Sheet.Settings }
            }
            if (config.isPaired) Home(hand, sendClipboard) else Welcome(scan, { SyncRepository.startGroup(); sheet = Sheet.Code }, { say(pair(it)) })
        }
        BeamLayer(hand)
        Note(note, Modifier.align(Alignment.BottomCenter))
    }

    if (scanning) QrScannerDialog(onScanned = { scanning = false; say(pair(it)) }, onDismiss = { scanning = false })
    when (sheet) {
        Sheet.Settings -> Bottom({ sheet = null }) { SettingsSheet(config, { sheet = Sheet.Code }, { sheet = null; scan() }, { sheet = null }) }
        Sheet.Code -> Bottom({ sheet = null }) { CodeSheet(config) }
        null -> {}
    }
}

@Composable
private fun Note(text: String?, modifier: Modifier) {
    var last by remember { mutableStateOf("") }
    if (text != null) last = text
    // Above the strip that shows what is being sent.
    val sending by Transfers.all.collectAsState()
    val lift by animateDpAsState(if (sending.isEmpty()) 76.dp else 152.dp, tween(220, easing = Look.EaseOut), label = "note")
    AnimatedVisibility(text != null, modifier.navigationBarsPadding().padding(bottom = lift), fadeIn(tween(200)), fadeOut(tween(120))) {
        Box(Modifier.padding(horizontal = 16.dp).clip(Corner).background(Look.colors.popover).border(1.dp, Look.colors.border, Corner).padding(horizontal = 14.dp, vertical = 10.dp)) {
            Words(last, style = Type.Label)
        }
    }
}

@Composable
private fun Welcome(scan: () -> Unit, startHere: () -> Unit, paste: (String) -> Unit) {
    var code by rememberSaveable { mutableStateOf("") }
    Column(Modifier.fillMaxSize().padding(16.dp).widthIn(max = 480.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Words("Copy on one device, paste on another. Every device needs BuddyClip and Tailscale.", color = Look.colors.mutedForeground)
        Spacer(Modifier.height(8.dp))
        Action("Scan a code from another device", scan, Modifier.fillMaxWidth(), Kind.Primary)
        Action("This is my first device", startHere, Modifier.fillMaxWidth())
        Spacer(Modifier.height(8.dp))
        Field(code, { code = it }, "Or paste a code")
        if (code.isNotBlank()) Action("Connect", { paste(code) }, Modifier.fillMaxWidth())
    }
}

private enum class Tab(val label: String) { Clipboard("Clipboard"), Photos("Photos"), Files("Files") }

@Composable
private fun Home(hand: BeamHand, sendClipboard: () -> Unit) {
    var tab by rememberSaveable { mutableStateOf(Tab.Clipboard) }
    var files by rememberSaveable { mutableStateOf(emptyList<Uri>()) }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { files = (it + files).distinct() }
    Column(Modifier.fillMaxSize()) {
        TailscaleOff()
        Row(Modifier.padding(horizontal = 16.dp, vertical = 8.dp).fillMaxWidth().clip(Corner).background(Look.colors.secondary).padding(3.dp)) {
            for (t in Tab.entries) {
                val on = t == tab
                val fill by animateColorAsState(if (on) Look.colors.background else Color.Transparent, tween(180, easing = Look.EaseOut), label = "tab")
                Box(
                    Modifier.weight(1f).clip(Corner).background(fill).clickable(role = Role.Tab) { tab = t }.height(38.dp),
                    contentAlignment = Alignment.Center,
                ) { Words(t.label, style = Type.Label, color = if (on) Look.colors.foreground else Look.colors.mutedForeground) }
            }
        }
        Box(Modifier.weight(1f)) {
            when (tab) {
                Tab.Clipboard -> Clips(hand)
                Tab.Photos -> Photos(hand)
                Tab.Files -> Files(hand, files)
            }
        }
        Sending()
        when (tab) {
            Tab.Clipboard -> Action("Send my clipboard", sendClipboard, Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp), Kind.Primary)
            Tab.Files -> Action("Choose files", { pick.launch(arrayOf("*/*")) }, Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp), Kind.Primary)
            Tab.Photos -> {}
        }
    }
}

/**
 * Where things go. Green outline when it is connected, red when it isn't. Holding the phone close
 * to another device switches to it, and a tap offers the rest.
 */
@Composable
private fun Machine(hand: BeamHand) {
    val devices by SyncRepository.devices.collectAsState()
    val near by SyncRepository.near.collectAsState()
    val config by SyncRepository.config.collectAsState()
    val c = Look.colors
    var choosing by remember { mutableStateOf(false) }
    val aim = remember(near, devices, hand.chosen) { hand.aim() ?: devices.firstOrNull() }
    val name = aim?.name ?: config.hostName.ifBlank { config.known.firstOrNull()?.name ?: "No device" }
    // A short drop or a fresh start isn't a failure yet.
    var lost by remember { mutableStateOf(false) }
    LaunchedEffect(aim == null) { if (aim == null) delay(3_000); lost = aim == null }
    val outline by animateColorAsState(if (lost && aim == null) c.destructive else if (aim == null) c.input else c.success, tween(180, easing = Look.EaseOut), label = "status")
    Box {
        Row(
            Modifier.clip(Corner).border(1.5.dp, outline, Corner)
                .clickable(role = Role.Button) { if (devices.size > 1) choosing = true else SyncRepository.reconnect() }
                .semantics(mergeDescendants = true) { contentDescription = "$name, ${if (aim != null) "connected" else "not connected"}" }
                .height(36.dp).padding(horizontal = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp),
        ) {
            Mark(symbol(aim?.platform ?: config.known.firstOrNull()?.platform), size = 17.dp)
            Words(name, Modifier.widthIn(max = 130.dp), Type.Label, lines = 1)
        }
        DropdownMenu(choosing, { choosing = false }, shape = Corner, containerColor = c.popover) {
            for (d in devices) {
                Row(
                    Modifier.clickable(enabled = d.canBeam) { hand.chosen = d.id; choosing = false }.widthIn(min = 200.dp).height(44.dp).padding(horizontal = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Mark(symbol(d.platform), size = 18.dp)
                    Words(d.name, Modifier.widthIn(max = 180.dp), if (d.id == aim?.id) Type.Label else Type.Body, lines = 1)
                    if (!d.canBeam) Words("Needs an update", style = Type.Small, color = c.metaForeground)
                }
            }
        }
    }
}

private fun symbol(platform: String?) = if (platform == "android" || platform == "ios") Glyph.Phone else Glyph.Laptop

/** Shown when Tailscale is off and no device is on the same network either. */
@Composable
private fun TailscaleOff() {
    val address by SyncRepository.address.collectAsState()
    val devices by SyncRepository.devices.collectAsState()
    val context = LocalContext.current
    // It takes a moment to find the address when the app starts.
    var waited by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { delay(1_500); waited = true }
    if (address != null || devices.isNotEmpty() || !waited) return
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp).height(48.dp), verticalAlignment = Alignment.CenterVertically) {
        Words("Tailscale is off", Modifier.weight(1f), color = Look.colors.warning)
        Action("Turn on", {
            val open = context.packageManager.getLaunchIntentForPackage("com.tailscale.ipn")
                ?: Intent(Intent.ACTION_VIEW, Uri.parse("https://tailscale.com/download/android"))
            context.startActivity(open)
        })
    }
}

@Composable
private fun Clips(hand: BeamHand) {
    val history by SyncRepository.history.collectAsState()
    val context = LocalContext.current
    if (history.isEmpty()) {
        Empty("Copy something on any of your devices and it shows up here.")
        return
    }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 8.dp)) {
        items(history, key = { it.id }) { clip ->
            val picture = remember(clip.id) { if (clip.isImage) decode(clip.payload, 512) else null }
            val item = remember(clip.id) { Item(picture, isFile = clip.fileName != null) { SyncRepository.Held(clip.mimeType, clip.payload, clip.fileName) } }
            Column(Modifier.clickable { SyncRepository.copy(context, clip); hand.message = "Copied" }.beamable(hand, item).padding(horizontal = 16.dp, vertical = 12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (picture != null) {
                        Image(picture.asImageBitmap(), "Picture", Modifier.size(56.dp).clip(Corner), contentScale = ContentScale.Crop)
                    } else if (clip.fileName != null) {
                        Mark(Glyph.File, size = 22.dp)
                    }
                    Column(Modifier.weight(1f)) {
                        Words(clip.preview(240), lines = 3)
                        Words("${clip.originName}, ${ago(clip.createdAtMs)}", Modifier.padding(top = 3.dp), Type.Small, Look.colors.metaForeground, lines = 1)
                    }
                }
            }
            Box(Modifier.fillMaxWidth().padding(start = 16.dp).height(1.dp).background(Look.colors.border))
        }
    }
}

private fun ago(ms: Long): String =
    if (System.currentTimeMillis() - ms < 60_000) "just now" else DateUtils.getRelativeTimeSpanString(ms, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS).toString()

private fun decode(bytes: ByteArray, max: Int): Bitmap? = runCatching {
    val size = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, size)
    var step = 1
    while (maxOf(size.outWidth, size.outHeight) / (step * 2) >= max) step *= 2
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = step })
}.getOrNull()

private val photoPermissions: Array<String> = when {
    Build.VERSION.SDK_INT >= 34 -> arrayOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
    Build.VERSION.SDK_INT >= 33 -> arrayOf(Manifest.permission.READ_MEDIA_IMAGES)
    else -> arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
}

private fun granted(context: Context, p: String) = ContextCompat.checkSelfPermission(context, p) == PackageManager.PERMISSION_GRANTED

@Composable
private fun Photos(hand: BeamHand) {
    val context = LocalContext.current
    var round by remember { mutableIntStateOf(0) }
    val allowed = remember(round) { photoPermissions.any { granted(context, it) } }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { round++ }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { round++ }
    if (!allowed) {
        Column(Modifier.fillMaxSize().padding(16.dp)) {
            Words("Your recent photos appear here, ready to drag to another device.", color = Look.colors.mutedForeground)
            Action("Show my photos", { ask.launch(photoPermissions) }, Modifier.padding(top = 8.dp), Kind.Primary)
        }
        return
    }
    val photos by produceState(emptyList<Uri>(), round) { value = withContext(Dispatchers.IO) { recentPhotos(context) } }
    LazyVerticalGrid(GridCells.Adaptive(108.dp), Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp, 4.dp, 16.dp, 16.dp), verticalArrangement = Arrangement.spacedBy(6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        items(photos, key = { it.toString() }) { uri ->
            val picture by produceState<Bitmap?>(null, uri) { value = withContext(Dispatchers.IO) { thumbnail(context, uri) } }
            val item = remember(uri, picture) { Item(picture) { SyncRepository.hold(context, uri) } }
            Box(Modifier.aspectRatio(1f).clip(Corner).background(Look.colors.secondary).beamable(hand, item).semantics { contentDescription = "Photo" }) {
                picture?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxSize().alpha(if (hand.held === item) 0.35f else 1f), contentScale = ContentScale.Crop) }
            }
        }
    }
}

private fun recentPhotos(context: Context): List<Uri> = runCatching {
    val at = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
    context.contentResolver.query(at, arrayOf(MediaStore.Images.Media._ID), null, null, "${MediaStore.Images.Media.DATE_ADDED} DESC")!!.use { c ->
        buildList { while (c.moveToNext() && size < 120) add(ContentUris.withAppendedId(at, c.getLong(0))) }
    }
}.getOrDefault(emptyList())

private fun thumbnail(context: Context, uri: Uri): Bitmap? = runCatching {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        context.contentResolver.loadThumbnail(uri, Size(360, 360), null)
    } else {
        context.contentResolver.openInputStream(uri)!!.use { decode(it.readBytes(), 360) }
    }
}.getOrNull()?.let { if (it.config == Bitmap.Config.HARDWARE) it.copy(Bitmap.Config.ARGB_8888, false) else it }

@Composable
private fun Files(hand: BeamHand, files: List<Uri>) {
    val context = LocalContext.current
    if (files.isEmpty()) {
        Empty("Choose files up to 16 MB, then hold one and drag it off the side of the screen.")
        return
    }
    LazyColumn(Modifier.fillMaxSize()) {
        items(files, key = { it.toString() }) { uri ->
            val name = remember(uri) { SyncRepository.nameOf(context, uri) }
            val item = remember(uri) { Item(null, isFile = true) { SyncRepository.hold(context, uri, original = true) } }
            Row(Modifier.fillMaxWidth().beamable(hand, item).padding(horizontal = 16.dp).height(56.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Mark(Glyph.File, size = 22.dp)
                Words(name, lines = 1)
            }
            Box(Modifier.fillMaxWidth().padding(start = 50.dp).height(1.dp).background(Look.colors.border))
        }
    }
}

@Composable
private fun Empty(text: String) = Box(Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 12.dp)) { Words(text, color = Look.colors.mutedForeground) }

@Composable
private fun Field(value: String, onChange: (String) -> Unit, hint: String) {
    val c = Look.colors
    BasicTextField(
        value, onChange, Modifier.fillMaxWidth().semantics { contentDescription = hint },
        singleLine = true, textStyle = Type.Body.copy(color = c.foreground), cursorBrush = SolidColor(c.primary),
        decorationBox = { inner ->
            Box(Modifier.clip(Corner).border(1.dp, c.input, Corner).height(44.dp).padding(horizontal = 12.dp), contentAlignment = Alignment.CenterStart) {
                if (value.isEmpty()) Words(hint, color = c.metaForeground)
                inner()
            }
        },
    )
}

@Composable
private fun Bottom(close: () -> Unit, content: @Composable () -> Unit) = ModalBottomSheet(close, containerColor = Look.colors.popover, dragHandle = null) {
    Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp).navigationBarsPadding()) { content() }
}

@Composable
private fun Toggle(title: String, on: Boolean, change: (Boolean) -> Unit) = Row(Modifier.fillMaxWidth().height(52.dp), verticalAlignment = Alignment.CenterVertically) {
    Words(title, Modifier.weight(1f))
    Switch(on, change, colors = SwitchDefaults.colors(checkedTrackColor = Look.colors.foreground, checkedThumbColor = Look.colors.background))
}

@Composable
private fun SettingsSheet(config: BuddyClipConfig, showCode: () -> Unit, scan: () -> Unit, close: () -> Unit) {
    val context = LocalContext.current
    var name by remember { mutableStateOf(config.deviceName) }
    var leaving by remember { mutableStateOf(false) }
    var detects by remember { mutableStateOf(CopyPromptNotifier.isCopyDetectionEnabled(context)) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { detects = CopyPromptNotifier.isCopyDetectionEnabled(context) }
    DisposableEffect(Unit) {
        onDispose {
            if (name.isNotBlank() && name != config.deviceName && SyncRepository.config.value.isPaired) {
                SyncRepository.save { it.copy(deviceName = name.trim()) }
                BuddyClipSyncService.restart(context)
            }
        }
    }
    Words("Settings", Modifier.padding(bottom = 12.dp), Type.Heading)
    Action("Add a device", showCode, Modifier.fillMaxWidth(), Kind.Primary)
    Action("Join another group", scan, Modifier.fillMaxWidth())
    Words("This phone's name", Modifier.padding(top = 12.dp, bottom = 6.dp), Type.SmallMedium, Look.colors.mutedForeground)
    Field(name, { name = it }, "Name")
    Spacer(Modifier.height(8.dp))
    Toggle("Send my clipboard when I open the app", config.autoSyncOnOpen) { v -> SyncRepository.save { it.copy(autoSyncOnOpen = v) } }
    Toggle("Copy what arrives to this phone", config.autoWriteClipboard) { v -> SyncRepository.save { it.copy(autoWriteClipboard = v) } }
    Toggle("Notify me when something arrives", config.showClipNotification) { v -> SyncRepository.save { it.copy(showClipNotification = v) } }
    Toggle("Offer to send after I copy", detects) { context.startActivity(Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Action("Clear history", { SyncRepository.clearHistory(); close() }, kind = Kind.Ghost)
        Action(if (leaving) "Tap again to leave" else "Leave this group", { if (leaving) { SyncRepository.leaveGroup(); close() } else leaving = true }, kind = Kind.Destructive)
    }
}

@Composable
private fun CodeSheet(config: BuddyClipConfig) {
    val address by SyncRepository.address.collectAsState()
    val answer = remember(address, config.keyBase64) { Blood.code(config.keyBase64, config.deviceName) }
    Words("Add a device", Modifier.padding(bottom = 6.dp), Type.Heading)
    if (!answer.ok) {
        Words("Turn on Tailscale on this phone to show its code.", color = Look.colors.mutedForeground)
        return
    }
    Words("Scan this with BuddyClip on the other device. Anyone who has the code and is on your Tailscale network can read your clipboard.", color = Look.colors.mutedForeground)
    val code = remember(answer.text) { QRCodeWriter().encode(answer.text, BarcodeFormat.QR_CODE, 0, 0) }
    // Always dark on white: many scanners can't read it the other way round.
    Canvas(Modifier.padding(vertical = 16.dp).fillMaxWidth().widthIn(max = 320.dp).aspectRatio(1f).clip(Corner).background(Color.White).padding(8.dp).semantics { contentDescription = "Pairing code" }) {
        val cell = size.width / code.width
        for (y in 0 until code.height) for (x in 0 until code.width) {
            if (code[x, y]) drawRect(Color.Black, androidx.compose.ui.geometry.Offset(x * cell, y * cell), androidx.compose.ui.geometry.Size(cell + 0.5f, cell + 0.5f))
        }
    }
}
