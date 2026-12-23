package dev.buddyclip.app

import android.content.Context
import android.graphics.Bitmap
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

enum class Step { Moving, Waiting, Done, Failed }

/** Something on its way to other devices. [done] is what they have really received. */
data class Transfer(
    val id: String,
    val to: String,
    val picture: Bitmap?,
    val isFile: Boolean,
    val done: Long = 0,
    val total: Long = 0,
    val step: Step = Step.Moving,
    /** How each device is getting on. */
    val devices: Map<String, Report> = emptyMap(),
) {
    val share get() = if (step == Step.Done) 1f else if (total <= 0) 0f else (done.toFloat() / total).coerceIn(0f, 1f)
    val isOver get() = step == Step.Done || step == Step.Failed
}

/** Keeps track of what is being sent, and keeps Wi-Fi at full speed meanwhile. */
object Transfers {
    private val main = Handler(Looper.getMainLooper())
    private val _all = MutableStateFlow<List<Transfer>>(emptyList())
    val all: StateFlow<List<Transfer>> = _all.asStateFlow()
    private var wifi: WifiManager.WifiLock? = null
    private var cpu: PowerManager.WakeLock? = null

    @Synchronized
    fun begin(context: Context, id: String, to: String, picture: Bitmap?, isFile: Boolean) {
        _all.value += Transfer(id, to, picture, isFile)
        hold(context.applicationContext)
    }

    @Synchronized
    fun drop(id: String) {
        _all.value = _all.value.filterNot { it.id == id }
        release()
    }

    /** It never got going, for example because the other device just left. */
    @Synchronized
    fun fail(id: String) {
        if (_all.value.none { it.id == id && !it.isOver }) return
        _all.value = _all.value.map { if (it.id == id) it.copy(step = Step.Failed) else it }
        main.postDelayed({ drop(id) }, 2_600)
    }

    @Synchronized
    fun clear() {
        _all.value = emptyList()
        release()
    }

    @Synchronized
    fun heard(r: Report) {
        var over = false
        _all.value = _all.value.let { all ->
            all.map { t ->
                if (t.id != r.text || t.isOver) return@map t
                val devices = t.devices + (r.from to r)
                // One that is away doesn't hold up the rest.
                val here = devices.values.filter { it.state != "waiting" }
                val step = when {
                    here.isEmpty() -> Step.Waiting
                    here.any { it.state == "moving" } -> Step.Moving
                    here.any { it.state == "done" } -> Step.Done
                    else -> Step.Failed
                }
                over = step == Step.Done || step == Step.Failed
                val slowest = (here.ifEmpty { devices.values }).minBy { if (it.total > 0) it.done.toFloat() / it.total else 0f }
                val only = (here.ifEmpty { devices.values }).singleOrNull()?.from
                val name = only?.let { id -> SyncRepository.devices.value.find { it.id == id }?.name }
                t.copy(to = if (here.size > 1) "${here.size} devices" else name ?: t.to, done = slowest.done, total = slowest.total, step = step, devices = devices)
            }
        }
        if (over) main.postDelayed({ drop(r.text) }, 1_800)
    }

    private fun hold(context: Context) {
        if (wifi == null) {
            val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) WifiManager.WIFI_MODE_FULL_LOW_LATENCY else @Suppress("DEPRECATION") WifiManager.WIFI_MODE_FULL_HIGH_PERF
            wifi = context.getSystemService(WifiManager::class.java)?.createWifiLock(mode, "buddyclip:send")?.apply { setReferenceCounted(false) }
            cpu = context.getSystemService(PowerManager::class.java)?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "buddyclip:send")?.apply { setReferenceCounted(false) }
        }
        runCatching { wifi?.acquire() }
        // Long enough for a slow photo, and never forgotten.
        runCatching { cpu?.acquire(120_000) }
    }

    private fun release() {
        if (_all.value.any { !it.isOver }) return
        runCatching { if (wifi?.isHeld == true) wifi?.release() }
        runCatching { if (cpu?.isHeld == true) cpu?.release() }
    }
}

/** What to say about everything on its way. */
fun List<Transfer>.words(): String {
    val now = filterNot { it.isOver }
    if (now.size > 1) return "Sending ${now.size} items to ${now[0].to}"
    val t = now.firstOrNull() ?: last()
    return when (t.step) {
        Step.Moving -> "Sending to ${t.to}"
        Step.Waiting -> "Waiting for ${t.to}"
        Step.Done -> if (t.isFile) "Saved in Downloads on ${t.to}" else "Copied to ${t.to}"
        Step.Failed -> "Couldn't send to ${t.to}"
    }
}

fun List<Transfer>.share(): Float {
    val now = filterNot { it.isOver }.ifEmpty { this }
    return now.map { it.share }.average().toFloat()
}

/** Shows what is on its way: the picture fills in through the beam's dots as it arrives there. */
@Composable
fun Sending(modifier: Modifier = Modifier) {
    val all by Transfers.all.collectAsState()
    var last by remember { mutableStateOf(all) }
    if (all.isNotEmpty()) last = all
    val c = Look.colors
    AnimatedVisibility(
        all.isNotEmpty(), modifier,
        fadeIn(tween(200, easing = Look.EaseOut)) + expandVertically(tween(240, easing = Look.EaseOut)),
        fadeOut(tween(140)) + shrinkVertically(tween(220, easing = Look.EaseOut)),
    ) {
        if (last.isEmpty()) return@AnimatedVisibility
        val t = last.firstOrNull { !it.isOver } ?: last.last()
        val real = last.share()
        val share by animateFloatAsState(real, tween(if (Look.still) 0 else 420, easing = LinearEasing), label = "share")
        val stuck = t.step == Step.Waiting || t.step == Step.Failed
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp).clip(Corner).background(c.secondary).padding(10.dp)
                .semantics(mergeDescendants = true) { progressBarRangeInfo = ProgressBarRangeInfo(real, 0f..1f) },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (t.picture != null) Arriving(t.picture, share) else Mark(Glyph.File, Modifier.padding(8.dp), 24.dp)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Words(last.words(), Modifier.weight(1f), Type.Label, lines = 1)
                    if (t.step == Step.Moving && real > 0f) Words("${(share * 100).roundToInt()}%", style = Type.Label, color = c.mutedForeground, lines = 1)
                }
                Dots(share, moving = t.step == Step.Moving, color = if (stuck) c.metaForeground else c.primary)
            }
        }
    }
}

private val BAYER = FloatArray(64) { i ->
    val x = i and 7
    val y = i shr 3
    var v = 0
    for (bit in 0..2) {
        val xb = (x shr bit) and 1
        val yb = (y shr bit) and 1
        v = v or ((xb xor yb) shl (5 - 2 * bit)) or (yb shl (4 - 2 * bit))
    }
    (v + 0.5f) / 64f
}

private fun bayer(x: Int, y: Int) = BAYER[((y and 7) shl 3) or (x and 7)]

@Composable
private fun Arriving(picture: Bitmap, share: Float) {
    val image = remember(picture) { picture.asImageBitmap() }
    val empty = Look.colors.input
    Canvas(Modifier.size(44.dp).clip(Corner)) {
        val side = min(image.width, image.height)
        drawImage(image, IntOffset((image.width - side) / 2, (image.height - side) / 2), IntSize(side, side), IntOffset.Zero, IntSize(size.width.toInt() + 1, size.height.toInt() + 1))
        if (share >= 1f) return@Canvas
        val cell = 4.dp.toPx().roundToInt().toFloat()
        for (y in 0..(size.height / cell).toInt()) for (x in 0..(size.width / cell).toInt()) {
            if (bayer(x, y) >= share) drawRect(empty, Offset(x * cell, y * cell), Size(cell, cell))
        }
    }
}

/** A bar of the beam's dots. Its front dissolves, and a light runs along it while things move. */
@Composable
private fun Dots(share: Float, moving: Boolean, color: androidx.compose.ui.graphics.Color) {
    val empty = Look.colors.input
    val run = if (moving && !Look.still) {
        rememberInfiniteTransition(label = "run").animateFloat(-0.2f, 1.2f, infiniteRepeatable(tween(1_300, easing = LinearEasing), RepeatMode.Restart), label = "light").value
    } else {
        -1f
    }
    Canvas(Modifier.fillMaxWidth().height(8.dp)) {
        val cell = 4.dp.toPx().roundToInt().toFloat()
        val across = ceil(size.width / cell).toInt()
        val dot = Size(cell - 1.dp.toPx(), cell - 1.dp.toPx())
        for (x in 0 until across) {
            val at = (x + 0.5f) / across
            // Solid behind the front, scattered dots just ahead of it.
            val filled = if (share >= 1f) 1f else ((share - at) / 0.10f + 0.5f).coerceIn(0f, 1f)
            val light = max(0f, 1f - abs(at - run) / 0.13f)
            for (y in 0..1) {
                val threshold = bayer(x, y * 3 + 1)
                val on = filled > threshold || light * 0.75f > threshold
                drawRect(if (on) color else empty, Offset(x * cell, y * cell), dot, alpha = if (on && filled <= threshold) 0.55f else 1f)
            }
        }
    }
}
