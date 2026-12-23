package dev.buddyclip.app

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.media.ExifInterface
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.provider.OpenableColumns
import androidx.core.content.FileProvider
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

const val TEXT = "text/plain;charset=utf-8"
const val MAX_BYTES = 16 * 1024 * 1024

/** Photos are sent at this size: sharp on any screen, and there in a moment. */
private const val PHOTO_SIDE = 2_048
/** Screenshots are full of small text, so they keep more. */
private const val PNG_SIDE = 2_600
private const val LIGHT_ENOUGH = 700_000L

class Clip(
    val id: String,
    val originName: String,
    val mimeType: String,
    val payload: ByteArray,
    val createdAtMs: Long,
    val fileName: String? = null,
) {
    val isText get() = mimeType.startsWith("text/")
    val isImage get() = mimeType.startsWith("image/")
    val text get() = if (isText) payload.decodeToString() else null

    fun preview(max: Int = 120): String = fileName
        ?: text?.replace(Regex("\\s+"), " ")?.trim()?.let { if (it.length > max) it.take(max) + "…" else it }
        ?: "Image"
}

sealed interface Sent {
    data class To(val where: String) : Sent
    /** On its way. [Transfers] knows when it is there. */
    data class Sending(val where: String) : Sent
    data object Unchanged : Sent
    data object Empty : Sent
    data object Private : Sent
    data class Failed(val why: String) : Sent

    fun message() = when (this) {
        is To -> "Copied to $where"
        is Sending -> "Sending to $where"
        Unchanged -> "Already on your devices"
        Empty -> "Nothing to send"
        Private -> "Passwords are never sent"
        is Failed -> why
    }
}

data class Near(val level: Float, val near: Boolean, val atMs: Long)

/** Everything the screens show, and everything they can do. */
object SyncRepository {
    private const val MAX_HISTORY = 25
    private const val FRESH_NEAR_MS = 6_000L

    private lateinit var app: Context
    private lateinit var store: SecureConfigStore
    private val main = Handler(Looper.getMainLooper())

    @Volatile
    private var engine: Engine? = null

    private val _config = MutableStateFlow(BuddyClipConfig())
    val config: StateFlow<BuddyClipConfig> = _config.asStateFlow()

    private val _devices = MutableStateFlow<List<Device>>(emptyList())
    val devices: StateFlow<List<Device>> = _devices.asStateFlow()

    /** This phone's Tailscale address, or null while Tailscale is off. */
    private val _address = MutableStateFlow<String?>(null)
    val address: StateFlow<String?> = _address.asStateFlow()

    private val _history = MutableStateFlow<List<Clip>>(emptyList())
    val history: StateFlow<List<Clip>> = _history.asStateFlow()

    private val _near = MutableStateFlow<Map<String, Near>>(emptyMap())
    val near: StateFlow<Map<String, Near>> = _near.asStateFlow()

    /** Beam signals from other devices, with who sent them. */
    private val _beams = MutableSharedFlow<Pair<String, BeamSignal>>(extraBufferCapacity = 64)
    val beams: SharedFlow<Pair<String, BeamSignal>> = _beams.asSharedFlow()

    @Volatile
    var onBeacons: ((List<String>, Long) -> Unit)? = null

    /** What the Android clipboard is known to hold, so our own writes aren't sent back. */
    @Volatile
    private var lastDigest: String? = null

    fun init(context: Context) {
        app = context.applicationContext
        store = SecureConfigStore(app)
        _config.value = store.load()
    }

    val isRunning get() = engine != null

    @Synchronized
    fun start(onClip: (Clip, Boolean) -> Unit) {
        if (engine != null || !_config.value.isPaired) return
        engine = Engine(_config.value) { report, payload -> handle(report, payload, onClip) }
    }

    @Synchronized
    fun stop() {
        engine?.stop()
        engine = null
        Transfers.clear()
        _devices.value = emptyList()
        _address.value = null
    }

    private fun tell(command: Command, payload: ByteArray = ByteArray(0)) {
        engine?.send(command, payload)
    }

    fun reconnect() = tell(Command("reconnect"))
    fun askForBeacons() = tell(Command("beacons"))
    fun heard(uuid: String, rssi: Int) = tell(Command("heard", uuid = uuid, rssi = rssi))

    fun save(change: (BuddyClipConfig) -> BuddyClipConfig) {
        synchronized(store) {
            _config.value = change(_config.value)
            store.save(_config.value)
        }
    }

    fun pair(code: String): Blood.Answer {
        val a = Blood.readCode(code)
        if (!a.ok) return a
        BuddyClipSyncService.stop(app)
        save {
            // Another group's devices don't belong in this one.
            val known = if (it.keyBase64 == a.key) it.known else emptyList()
            it.copy(
                host = a.host.substringBeforeLast(':'),
                port = a.host.substringAfterLast(':').toInt(),
                hostName = a.name,
                keyBase64 = a.key,
                known = known,
            )
        }
        BuddyClipSyncService.start(app)
        return a
    }

    /** Starts a new group with this phone in it, for when there is no other device yet. */
    fun startGroup() {
        val a = Blood.newKey()
        if (!a.ok) return
        save { it.copy(host = "", hostName = "", keyBase64 = a.key, known = emptyList()) }
        BuddyClipSyncService.start(app)
    }

    fun leaveGroup() {
        BuddyClipSyncService.stop(app)
        store.clear()
        _config.value = BuddyClipConfig()
        _history.value = emptyList()
        _near.value = emptyMap()
        sharedImages().deleteRecursively()
    }

    fun clearHistory() {
        val now = System.currentTimeMillis()
        save { it.copy(historyClearedAtMs = now) }
        _history.value = emptyList()
        tell(Command("clear", atMs = now))
    }

    // -- From the engine --------------------------------------------------------------------------

    private fun handle(r: Report, payload: ByteArray, onClip: (Clip, Boolean) -> Unit) {
        when (r.event) {
            "listening" -> _address.value = r.text.ifEmpty { null }
            "devices" -> {
                _devices.value = r.devices
                BuddyClipTileService.requestUpdate(app)
                if (onBeacons != null) askForBeacons()
            }
            "known" -> {
                save { it.copy(known = r.known) }
                if (onBeacons != null) askForBeacons()
            }
            "beacons" -> onBeacons?.invoke(r.text.split(' '), r.atMs)
            "near" -> _near.value += r.from to Near(r.level.toFloat(), r.near, System.currentTimeMillis())
            "cleared" -> {
                save { it.copy(historyClearedAtMs = maxOf(it.historyClearedAtMs, r.atMs)) }
                _history.value = _history.value.filter { it.createdAtMs > r.atMs }
            }
            "transfer" -> Transfers.heard(r)
            "sent" -> if (!r.ok) Transfers.fail(r.text)
            "beam" -> r.signal?.let { _beams.tryEmit(r.from to it) }
            "clip" -> {
                val m = r.meta ?: return
                val clip = Clip(m.id, m.originName, m.mimeType, payload, m.createdAtMs, m.fileName)
                remember(clip)
                if (!r.fresh) return
                val ok = takeIn(clip)
                if (m.beamId != null) {
                    val landed = BeamSignal("landed", m.beamId, ok = ok)
                    signal(m.originId, landed)
                    _beams.tryEmit(m.originId to landed)
                }
                onClip(clip, ok)
            }
        }
    }

    private fun remember(clip: Clip) {
        if (_history.value.any { it.id == clip.id }) return
        _history.value = (listOf(clip) + _history.value).take(MAX_HISTORY)
    }

    /** The device being held close, if any. */
    fun nearest(): Device? {
        val now = System.currentTimeMillis()
        val close = _near.value.filter { it.value.near && now - it.value.atMs < FRESH_NEAR_MS }
        return _devices.value.filter { it.canBeam && it.id in close }.maxByOrNull { close.getValue(it.id).level }
    }

    // -- Receiving --------------------------------------------------------------------------------

    private fun takeIn(clip: Clip): Boolean {
        if (!clip.isText && !clip.isImage) return saveToDownloads(clip)
        if (!_config.value.autoWriteClipboard) return true
        var ok = false
        val done = CountDownLatch(1)
        main.post {
            ok = copy(app, clip)
            done.countDown()
        }
        done.await(800, TimeUnit.MILLISECONDS)
        return ok
    }

    private fun saveToDownloads(clip: Clip): Boolean = runCatching {
        val name = clip.fileName ?: "BuddyClip file"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, name)
                put(MediaStore.Downloads.MIME_TYPE, clip.mimeType)
            }
            val uri = app.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)!!
            app.contentResolver.openOutputStream(uri)!!.use { it.write(clip.payload) }
        } else {
            val dir = app.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)!!
            File(dir, File(name).name).writeBytes(clip.payload)
        }
        true
    }.getOrDefault(false)

    private fun sharedImages() = File(app.cacheDir, "clip_share")

    /** Puts a clip on the Android clipboard. */
    fun copy(context: Context, clip: Clip): Boolean {
        val cm = context.getSystemService(ClipboardManager::class.java) ?: return false
        CopyPromptNotifier.markSelfWrite()
        val ok = runCatching {
            val data = if (clip.isText) {
                ClipData.newPlainText("BuddyClip", clip.text)
            } else {
                val dir = sharedImages().apply { mkdirs() }
                dir.listFiles()?.forEach { it.delete() }
                val file = File(dir, "clip_${System.currentTimeMillis()}.${if ("jpeg" in clip.mimeType) "jpg" else "png"}")
                file.writeBytes(clip.payload)
                val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
                ClipData.newUri(context.contentResolver, "BuddyClip", uri)
            }
            cm.setPrimaryClip(data)
        }.isSuccess
        if (ok) lastDigest = digest(clip.mimeType, clip.payload)
        return ok
    }

    // -- Sending ----------------------------------------------------------------------------------

    /** Reads the Android clipboard and shares it. Android allows this only from a focused window. */
    fun sendClipboard(context: Context, onlyIfNew: Boolean): Sent {
        val data = context.getSystemService(ClipboardManager::class.java)?.primaryClip ?: return Sent.Empty
        if (data.itemCount == 0) return Sent.Empty
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            data.description?.extras?.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE) == true
        ) {
            return Sent.Private
        }
        val item = data.getItemAt(0)
        item.uri?.let { uri ->
            val mime = context.contentResolver.getType(uri)?.lowercase()
            if (mime?.startsWith("image/") == true) {
                val held = hold(context, uri, mime) ?: return Sent.Failed("That image is too large to send")
                return share(held.mime, held.bytes, onlyIfNew)
            }
        }
        val text = item.coerceToText(context)?.toString()
        if (text.isNullOrEmpty()) return Sent.Empty
        return share(TEXT, text.toByteArray(), onlyIfNew)
    }

    fun sendText(text: String) = share(TEXT, text.toByteArray())

    /** Copies something to every device. */
    fun share(mime: String, bytes: ByteArray, onlyIfNew: Boolean = false, picture: Bitmap? = null): Sent {
        if (!_config.value.isPaired) return Sent.Failed("Open BuddyClip and connect a device first")
        if (bytes.isEmpty()) return Sent.Empty
        if (bytes.size > MAX_BYTES) return Sent.Failed("That is larger than 16 MB")
        val digest = digest(mime, bytes)
        if (onlyIfNew && digest == lastDigest) return Sent.Unchanged
        if (!isRunning) BuddyClipSyncService.start(app)
        if (!isRunning) BuddyClipSyncService.startEngine(app)
        val e = engine ?: return Sent.Failed("BuddyClip could not start")
        lastDigest = digest
        val id = UUID.randomUUID().toString()
        val to = _devices.value
        val where = when (to.size) {
            0 -> _config.value.known.singleOrNull()?.name ?: "your devices"
            1 -> to[0].name
            else -> "${to.size} devices"
        }
        val isImage = mime.startsWith("image/")
        if (isImage) Transfers.begin(app, id, where, picture ?: small(bytes), isFile = false)
        e.send(Command("share", id = id, mime = mime), bytes)
        remember(Clip(id, _config.value.deviceName, mime, bytes, System.currentTimeMillis()))
        return if (isImage) Sent.Sending(where) else if (to.isEmpty()) Sent.To("$where once connected") else Sent.To(where)
    }

    fun signal(to: String, signal: BeamSignal) = tell(Command("signal", to = to, signal = signal))

    /** Shows a transfer at once, while the item is still being read. Give the id to [beam] or [Transfers.drop]. */
    fun expect(to: Device, picture: Bitmap?, isFile: Boolean): String {
        val id = UUID.randomUUID().toString()
        Transfers.begin(app, id, to.name, picture, isFile)
        return id
    }

    fun beam(to: String, beamId: String, item: Held, id: String) {
        if (engine == null) return Transfers.fail(id)
        tell(Command("beam", id = id, mime = item.mime, fileName = item.name, to = to, beamId = beamId), item.bytes)
    }

    /** Something read into memory, ready to send. */
    class Held(val mime: String, val bytes: ByteArray, val name: String?)

    /**
     * Reads a file or photo. Photos become a JPEG that travels fast and opens everywhere, unless
     * [original] asks for the file itself. Null when it can't be read or is over 16 MB.
     */
    fun hold(context: Context, uri: Uri, mimeHint: String? = null, original: Boolean = false): Held? = runCatching {
        val resolver = context.contentResolver
        val mime = (mimeHint ?: resolver.getType(uri) ?: "application/octet-stream").lowercase()
        if (mime.startsWith("image/") && !original) runCatching { lighter(context, uri, mime) }.getOrNull()?.let { return@runCatching it }
        val out = ByteArrayOutputStream()
        resolver.openInputStream(uri)!!.use { input ->
            val chunk = ByteArray(65_536)
            while (true) {
                val n = input.read(chunk)
                if (n < 0) break
                out.write(chunk, 0, n)
                if (out.size() > MAX_BYTES) return@runCatching null
            }
        }
        if (out.size() == 0) return@runCatching null
        // Pictures go on the clipboard, so an original that should be kept travels as a plain file.
        if (original) return@runCatching Held("application/octet-stream", out.toByteArray(), nameOf(context, uri))
        val name = if (mime.startsWith("image/")) null else nameOf(context, uri)
        Held(mime, out.toByteArray(), name)
    }.getOrNull()

    /** The photo at a size that travels fast, or null when it is best sent as it is. */
    private fun lighter(context: Context, uri: Uri, mime: String): Held? {
        val isPng = mime == "image/png"
        val opensAnywhere = isPng || mime == "image/jpeg"
        val size = runCatching { context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length } }.getOrNull() ?: -1L
        // Not everything that opens a photo knows how to turn it upright.
        val upright = mime != "image/jpeg" || runCatching {
            context.contentResolver.openInputStream(uri)!!.use { ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL) } <= ExifInterface.ORIENTATION_NORMAL
        }.getOrDefault(true)
        if (opensAnywhere && upright && size in 1..LIGHT_ENOUGH) return null
        val limit = if (isPng) PNG_SIDE else PHOTO_SIDE
        val bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { decoder, info, _ ->
            val k = limit.toFloat() / maxOf(info.size.width, info.size.height)
            if (k < 1f) decoder.setTargetSize((info.size.width * k).toInt().coerceAtLeast(1), (info.size.height * k).toInt().coerceAtLeast(1))
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        }
        val out = ByteArrayOutputStream()
        if (seeThrough(bitmap)) { // JPEG would fill it with black
            if (isPng) return null
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
            return Held("image/png", out.toByteArray(), null).takeIf { out.size() <= MAX_BYTES }
        }
        bitmap.compress(Bitmap.CompressFormat.JPEG, if (isPng) 90 else 84, out)
        if (opensAnywhere && upright && size > 0 && out.size() >= size) return null
        return Held("image/jpeg", out.toByteArray(), null)
    }

    private fun seeThrough(bitmap: Bitmap): Boolean {
        if (!bitmap.hasAlpha()) return false
        val tiny = Bitmap.createScaledBitmap(bitmap, 48, 48, true)
        val pixels = IntArray(48 * 48).also { tiny.getPixels(it, 0, 48, 0, 0, 48, 48) }
        return pixels.any { (it ushr 24) < 250 }
    }

    private fun small(bytes: ByteArray): Bitmap? = runCatching {
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(java.nio.ByteBuffer.wrap(bytes))) { decoder, info, _ ->
            val k = 160f / minOf(info.size.width, info.size.height)
            if (k < 1f) decoder.setTargetSize((info.size.width * k).toInt().coerceAtLeast(1), (info.size.height * k).toInt().coerceAtLeast(1))
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        }
    }.getOrNull()

    fun nameOf(context: Context, uri: Uri): String =
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { if (it.moveToFirst()) it.getString(0) else null } ?: "File"

    private fun digest(mime: String, payload: ByteArray): String {
        val md = MessageDigest.getInstance("SHA-256")
        md.update(mime.toByteArray())
        md.update(0)
        return md.digest(payload).joinToString("") { "%02x".format(it) }
    }
}
