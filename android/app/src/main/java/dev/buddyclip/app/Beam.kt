package dev.buddyclip.app

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Paint
import android.util.Base64
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.statusBars
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.addOutline
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import java.io.ByteArrayOutputStream
import java.util.UUID
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Something on screen that can be picked up. */
class Item(val picture: Bitmap?, val isFile: Boolean = false, val load: suspend () -> SyncRepository.Held?)

/** The phone's part of the beam: what is in the hand, where it is, and who it is going to. */
@Stable
class BeamHand(private val scope: CoroutineScope, still: Boolean) {
    val outgoing = Blood.Scene(receiving = false, still = still)
    val incoming = Blood.Scene(receiving = true, still = still)

    /** Changes when a signal needs drawing, to wake the frame loop. */
    var stir by mutableLongStateOf(0L)
        private set
    var held by mutableStateOf<Item?>(null)
        private set
    var finger by mutableStateOf(Offset.Zero)
        private set
    var arriving by mutableStateOf<Bitmap?>(null)
        private set
    var message by mutableStateOf<String?>(null)

    /** Where the person last chose to send, used when nothing is close by. */
    var chosen by mutableStateOf<String?>(null)
    var screen = Size.Zero

    private var id = ""
    private var target: Device? = null
    private var loading: Deferred<SyncRepository.Held?>? = null
    private var pushed = 0f
    private var edge = Edge.RIGHT
    private var sentAt = 0L
    private var introduced = false
    private var levelAtStart = 0f

    fun aim(): Device? = SyncRepository.nearest()
        ?: SyncRepository.devices.value.filter { it.canBeam }.let { all -> all.find { it.id == chosen } ?: all.firstOrNull() }

    private fun level(): Float {
        val near = SyncRepository.near.value[target?.id] ?: return 0f
        return if (System.currentTimeMillis() - near.atMs < 3_000) near.level else 0f
    }

    fun pickUp(item: Item, at: Offset, haptics: HapticFeedback) {
        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
        id = UUID.randomUUID().toString()
        target = aim()
        held = item
        finger = at
        pushed = 0f
        introduced = false
        levelAtStart = level()
        loading = scope.async(Dispatchers.IO) { item.load() }
        if (target == null) message = "No device to send to yet"
        stir++
    }

    fun move(to: Offset) {
        finger = to
    }

    /** Runs every frame while something is held. */
    fun tick(haptics: HapticFeedback) {
        val to = target ?: return
        if (held == null || screen.width <= 0f) return
        val fromSide = min(finger.x, screen.width - finger.x).coerceAtLeast(0f)
        val byHand = 1f - ((fromSide / screen.width - 0.05f) / 0.40f).coerceIn(0f, 1f)
        val level = level()
        // Held close to the other device, the light comes on before you drag at all.
        val now = max(byHand, level * 0.55f)
        // Leaving through our left side means arriving through the other screen's right side.
        if (byHand > 0.02f) edge = if (finger.x < screen.width / 2) Edge.RIGHT else Edge.LEFT
        if (now >= 0.98f && pushed < 0.98f) haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        pushed = now
        val along = (finger.y / screen.height).coerceIn(0.08f, 0.92f)
        outgoing.hover(id, edge, along, now)
        val time = System.nanoTime()
        if (time - sentAt > 15_000_000) {
            sentAt = time
            val thumb = if (introduced) null else held?.picture?.let(::thumbnail)
            introduced = true
            SyncRepository.signal(to.id, BeamSignal("hover", id, edge.wire, along.toDouble(), now.toDouble(), thumb))
        }
        // Brought right up to the other device: that is as good as letting go over the edge.
        if (level > 0.9f && level - levelAtStart > 0.2f) letGo(haptics, near = true)
    }

    fun letGo(haptics: HapticFeedback, near: Boolean = false) {
        if (held == null) return
        val to = target
        val load = loading
        val beam = id
        val picture = held?.picture
        val isFile = held?.isFile == true
        held = null
        if (to == null) return
        if (pushed < 0.8f && !near) {
            outgoing.cancel(beam)
            SyncRepository.signal(to.id, BeamSignal("cancel", beam))
            load?.cancel()
            return
        }
        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
        outgoing.release(beam)
        val transfer = SyncRepository.expect(to, picture, isFile)
        scope.launch {
            val item = load?.await()
            if (item == null) {
                Transfers.drop(transfer)
                SyncRepository.signal(to.id, BeamSignal("cancel", beam))
                message = "That can't be read, or is larger than 16 MB"
            } else {
                SyncRepository.beam(to.id, beam, item, transfer)
            }
        }
    }

    fun drop() {
        held?.let { target?.let { to -> SyncRepository.signal(to.id, BeamSignal("cancel", id)) } }
        outgoing.cancel(id)
        held = null
    }

    fun take(signal: BeamSignal) {
        when (signal.t) {
            "hover" -> {
                signal.thumb?.let { arriving = picture(it) }
                val side = Edge.entries.find { it.wire == signal.edge } ?: Edge.RIGHT
                incoming.hover(signal.beamId, side, signal.along?.toFloat() ?: 0.5f, signal.progress?.toFloat() ?: 0f)
            }
            "cancel" -> incoming.cancel(signal.beamId)
            "drop" -> incoming.release(signal.beamId)
            "landed" -> {
                incoming.land(signal.beamId, signal.ok == true)
                if (signal.beamId == id && signal.ok == false) message = "${target?.name ?: "The other device"} couldn't take it"
            }
        }
        stir++
    }

    private fun thumbnail(from: Bitmap): String {
        val k = 264f / max(from.width, from.height)
        val small = if (k < 1f) Bitmap.createScaledBitmap(from, max(1, (from.width * k).toInt()), max(1, (from.height * k).toInt()), true) else from
        val out = ByteArrayOutputStream()
        small.compress(Bitmap.CompressFormat.JPEG, 80, out)
        return Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
    }

    private fun picture(b64: String): Bitmap? = runCatching {
        val bytes = Base64.decode(b64, Base64.DEFAULT)
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
    }.getOrNull()
}

/** Hold, then drag off either side of the screen. */
fun Modifier.beamable(hand: BeamHand, item: Item) = composed {
    val haptics = LocalHapticFeedback.current
    var origin by remember { mutableStateOf(Offset.Zero) }
    onGloballyPositioned { origin = it.positionInRoot() }.pointerInput(item) {
        detectDragGesturesAfterLongPress(
            onDragStart = { hand.pickUp(item, origin + it, haptics) },
            onDrag = { change, by ->
                change.consume()
                hand.move(hand.finger + by)
            },
            onDragEnd = { hand.letGo(haptics) },
            onDragCancel = { hand.drop() },
        )
    }
}

@Composable
fun rememberBeamHand(): BeamHand {
    val scope = rememberCoroutineScope()
    val still = Look.still
    val hand = remember { BeamHand(scope, still) }
    LaunchedEffect(hand) { SyncRepository.beams.collect { (_, signal) -> hand.take(signal) } }
    return hand
}

/** Drawn over the whole screen: both glows, the item in the hand and the one arriving. */
@Composable
fun BeamLayer(hand: BeamHand, modifier: Modifier = Modifier) {
    val haptics = LocalHapticFeedback.current
    val colors = Look.colors
    var frame by remember { mutableLongStateOf(0L) }
    var leaving by remember { mutableStateOf(false) }
    var coming by remember { mutableStateOf(false) }
    // Middle of the status bar, which is where the camera sits.
    val bar = WindowInsets.statusBars.getTop(LocalDensity.current)
    val middle = if (bar > 0) bar / 2f else 24 * LocalDensity.current.density
    val paint = remember { Paint().apply { strokeCap = Paint.Cap.SQUARE; isAntiAlias = false } }

    // Runs only while there is something to draw.
    LaunchedEffect(hand.stir, middle) {
        var idle = 0
        while (idle < 3) {
            withFrameNanos { frame = it }
            hand.tick(haptics)
            val s = hand.screen
            val cell = cellSize(pixels)
            leaving = s.width > 0 && hand.outgoing.frame(s.width, s.height, cell, middle)
            coming = s.width > 0 && hand.incoming.frame(s.width, s.height, cell, middle)
            idle = if (hand.held != null || leaving || coming) 0 else idle + 1
        }
    }

    Canvas(modifier.fillMaxSize()) {
        pixels = density
        hand.screen = size
        if (frame < 0) return@Canvas // reading `frame` here is what redraws
        if (leaving) glow(hand.outgoing.out, paint, colors)
        if (coming) {
            glow(hand.incoming.out, paint, colors)
            arrival(hand.incoming.out, hand.arriving, colors, middle)
        }
        hand.held?.let { card(it.picture, hand.finger.x, hand.finger.y, 1.06f, 1f, colors) }
    }
}

private val CELL = 4.dp
private var pixels = 2f

/** Whole pixels, so neighbouring cells meet without a seam. */
private fun cellSize(density: Float) = (CELL.value * density).roundToInt().toFloat()

private fun DrawScope.glow(out: FloatArray, paint: Paint, c: Palette) {
    paint.strokeWidth = cellSize(density)
    drawIntoCanvas { canvas ->
        var at = 16
        listOf(c.glowCore, c.primary, c.glowRim).forEachIndexed { i, ink ->
            val n = out[i].toInt() * 2
            paint.color = ink.toArgb()
            canvas.nativeCanvas.drawPoints(out, at, n, paint)
            at += n
        }
    }
}

private fun DrawScope.card(picture: Bitmap?, x: Float, y: Float, scale: Float, alpha: Float, c: Palette) {
    val long = 116.dp.toPx() * scale
    val ratio = picture?.let { it.width.toFloat() / it.height } ?: 1.5f
    val w = if (ratio >= 1f) long else long * ratio
    val h = if (ratio >= 1f) long / ratio else long
    val outline = Path().apply { addOutline(Corner.createOutline(Size(w, h), layoutDirection, this@card)) }
    translate(x - w / 2, y - h / 2) {
        if (picture == null) {
            drawPath(outline, c.popover, alpha)
            drawPath(outline, c.input, alpha, Stroke(1.dp.toPx()))
            for (i in 0..2) {
                val lineY = h * (0.28f + 0.2f * i)
                drawLine(c.mutedForeground, Offset(w * 0.14f, lineY), Offset(w * (0.86f - 0.16f * i), lineY), 4.dp.toPx(), StrokeCap.Round, alpha = alpha)
            }
        } else {
            clipPath(outline) {
                drawImage(picture.asImageBitmap(), IntOffset.Zero, IntSize(picture.width, picture.height), IntOffset.Zero, IntSize(w.toInt() + 1, h.toInt() + 1), alpha)
            }
        }
    }
}

/** The item flies in behind an island that opens around the camera, as on the computer. */
private fun DrawScope.arrival(out: FloatArray, picture: Bitmap?, c: Palette, middle: Float) {
    if (out[6] > 0.01f) card(picture, out[3] * size.width, out[4] * size.height, out[5], out[6], c)
    val open = out[9]
    if (open <= 0f) return
    val u = 1.dp.toPx()
    val gulp = out[13]
    val w = (28 + 108 * open + 8 * gulp) * u
    val h = (28 + 5 * open + 6 * gulp) * u
    val x = size.width / 2
    val shown = (open / 0.2f).coerceAtMost(1f)
    drawRoundRect(Color.Black, Offset(x - w / 2, middle - h / 2), Size(w, h), CornerRadius(h / 2), alpha = shown)
    drawRoundRect(c.input, Offset(x - w / 2, middle - h / 2), Size(w, h), CornerRadius(h / 2), Stroke(u), shown)
    val inside = ((open - 0.6f) / 0.4f).coerceIn(0f, 1f)
    val side = w / 2 - 22 * u
    if (picture != null && out[14] > 0f) card(picture, x - side, middle, 0.19f, out[14] * inside, c)

    // A coral dot while it is on its way becomes the check mark once it is here.
    val k = out[10]
    val mx = x + side
    if (k < 1f) drawCircle(c.primary, 3 * u * (1 - k), Offset(mx, middle), inside)
    if (k <= 0f) return
    val mark = Path().apply {
        if (out[11] > 0f) {
            moveTo(mx - 4.5f * u, middle - 4.5f * u); lineTo(mx + 4.5f * u, middle + 4.5f * u)
            moveTo(mx + 4.5f * u, middle - 4.5f * u); lineTo(mx - 4.5f * u, middle + 4.5f * u)
        } else {
            moveTo(mx - 6 * u, middle + 0.5f * u); lineTo(mx - 2 * u, middle + 4.5f * u); lineTo(mx + 6 * u, middle - 4.5f * u)
        }
    }
    val drawn = Path()
    android.graphics.PathMeasure(mark.asAndroidPath(), false).run { getSegment(0f, length * k, drawn.asAndroidPath(), true) }
    val ink = if (out[11] > 0f) Color(0xFFF0607E) else Color(0xFFEEEFF1)
    drawPath(drawn, ink, inside, Stroke(2 * u, cap = StrokeCap.Round, join = StrokeJoin.Round))
}
