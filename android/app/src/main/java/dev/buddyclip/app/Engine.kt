package dev.buddyclip.app

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ConcurrentLinkedQueue

@Serializable
data class KnownDevice(
    @SerialName("device_id") val id: String,
    @SerialName("device_name") val name: String,
    val platform: String,
    val host: String,
    val port: Int,
    val local: List<String> = emptyList(),
)

@Serializable
data class Device(val id: String, val name: String, val platform: String, @SerialName("can_beam") val canBeam: Boolean)

@Serializable
data class ClipMeta(
    val id: String,
    @SerialName("created_at_ms") val createdAtMs: Long,
    @SerialName("origin_device_id") val originId: String,
    @SerialName("origin_device_name") val originName: String,
    @SerialName("mime_type") val mimeType: String,
    @SerialName("file_name") val fileName: String? = null,
    @SerialName("beam_id") val beamId: String? = null,
)

@Serializable
data class BeamSignal(
    val t: String,
    @SerialName("beam_id") val beamId: String = "",
    val edge: String? = null,
    val along: Double? = null,
    val progress: Double? = null,
    @SerialName("thumb_b64") val thumb: String? = null,
    val ok: Boolean? = null,
    val message: String? = null,
)

@Serializable
data class Report(
    val event: String,
    val devices: List<Device> = emptyList(),
    val known: List<KnownDevice> = emptyList(),
    val meta: ClipMeta? = null,
    val fresh: Boolean = false,
    val from: String = "",
    val signal: BeamSignal? = null,
    val text: String = "",
    val level: Double = 0.0,
    val near: Boolean = false,
    val ok: Boolean = true,
    @SerialName("at_ms") val atMs: Long = 0,
    val state: String = "",
    val done: Long = 0,
    val total: Long = 0,
)

@Serializable
private data class Start(
    val key: String,
    @SerialName("device_id") val deviceId: String,
    @SerialName("device_name") val deviceName: String,
    val seed: String,
    val known: List<KnownDevice>,
    @SerialName("cleared_ms") val clearedMs: Long,
)

@Serializable
data class Command(
    val cmd: String,
    val id: String = "",
    val mime: String = "",
    @SerialName("file_name") val fileName: String? = null,
    val to: String = "",
    @SerialName("beam_id") val beamId: String = "",
    val signal: BeamSignal? = null,
    val uuid: String = "",
    val rssi: Int = 0,
    @SerialName("at_ms") val atMs: Long = 0,
)

/** Gives the Blood engine a thread to live on and passes packets both ways. */
class Engine(config: BuddyClipConfig, private val onReport: (Report, ByteArray) -> Unit) : Blood.Host {
    private val queue = ConcurrentLinkedQueue<ByteArray>()
    private val wake = Blood.newWake()

    @Volatile
    private var over = false

    init {
        val start = Start(
            key = config.keyBase64,
            deviceId = config.deviceId,
            deviceName = config.deviceName,
            seed = if (config.host.isBlank()) "" else "${config.host}:${config.port}",
            known = config.known,
            clearedMs = config.historyClearedAtMs,
        )
        Thread({
            Blood.run(Blood.json.encodeToString(start).toByteArray(), wake, this)
            synchronized(this) {
                over = true
                Blood.closeWake(wake)
            }
        }, "buddyclip").start()
    }

    fun send(command: Command, payload: ByteArray = NOTHING) {
        val head = Blood.json.encodeToString(command).toByteArray()
        val packet = ByteBuffer.allocate(4 + head.size + payload.size).order(ByteOrder.LITTLE_ENDIAN)
        packet.putInt(head.size).put(head).put(payload)
        queue.add(packet.array())
        synchronized(this) { if (!over) Blood.wake(wake) }
    }

    fun stop() = send(Command("stop"))

    // Both run on the engine's thread.

    override fun next(): ByteArray? {
        val packet = queue.poll()
        // Reset the wake-up only once the queue is empty, then look again for a late arrival.
        if (packet == null) {
            Blood.quiet(wake)
            return queue.poll()
        }
        return packet
    }

    override fun emit(packet: ByteArray) {
        val size = ByteBuffer.wrap(packet).order(ByteOrder.LITTLE_ENDIAN).int
        val report = runCatching { Blood.json.decodeFromString<Report>(packet.decodeToString(4, 4 + size)) }.getOrNull() ?: return
        onReport(report, if (packet.size > 4 + size) packet.copyOfRange(4 + size, packet.size) else NOTHING)
    }

    private companion object {
        val NOTHING = ByteArray(0)
    }
}
