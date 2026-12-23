package dev.buddyclip.app

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** The Blood library: networking, encryption, the beam's timing and its dithered glow. */
object Blood {
    init {
        System.loadLibrary("buddyclip")
    }

    /** What the engine calls on its own thread. */
    interface Host {
        fun next(): ByteArray?
        fun emit(packet: ByteArray)
    }

    external fun newWake(): Int
    external fun wake(fd: Int)
    external fun quiet(fd: Int)
    external fun closeWake(fd: Int)
    external fun run(start: ByteArray, wake: Int, host: Any): Int
    private external fun ask(question: ByteArray): ByteArray

    private external fun sceneNew(scene: ByteBuffer, receiving: Boolean, still: Boolean)
    private external fun sceneHover(scene: ByteBuffer, id: Long, edge: Int, along: Float, progress: Float, now: Double)
    private external fun sceneCancel(scene: ByteBuffer, id: Long)
    private external fun sceneRelease(scene: ByteBuffer, id: Long, now: Double)
    private external fun sceneLand(scene: ByteBuffer, id: Long, ok: Boolean, now: Double)
    private external fun beamKey(id: ByteArray): Long
    private external fun sceneFrame(scene: ByteBuffer, now: Double, w: Float, h: Float, cell: Float, landY: Float, out: FloatArray): Boolean

    @Serializable
    private data class Question(val ask: String, val text: String = "", val key: String = "", val name: String = "")

    @Serializable
    data class Answer(
        val ok: Boolean = false,
        val text: String = "",
        val key: String = "",
        val host: String = "",
        val name: String = "",
        val fingerprint: String = "",
    )

    val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; explicitNulls = false }

    private fun question(q: Question): Answer =
        runCatching { json.decodeFromString<Answer>(ask(json.encodeToString(q).toByteArray()).decodeToString()) }
            .getOrDefault(Answer())

    fun readCode(text: String) = question(Question("read_code", text = text))
    fun newKey() = question(Question("new_key"))
    fun code(key: String, deviceName: String) = question(Question("code", key = key, name = deviceName))
    fun fingerprint(key: String) = question(Question("fingerprint", key = key)).fingerprint

    /** One half of a beam on this screen. Use it from one thread. */
    class Scene(receiving: Boolean, still: Boolean) {
        private val memory = ByteBuffer.allocateDirect(128).order(ByteOrder.nativeOrder())

        /** 16 numbers, then the x, y centres of the lit cells. */
        val out = FloatArray(16 + 2 * 24_000)

        init {
            sceneNew(memory, receiving, still)
        }

        private fun now() = System.nanoTime() / 1e9

        fun hover(id: String, edge: Edge, along: Float, progress: Float) =
            sceneHover(memory, beamKey(id.toByteArray()), edge.ordinal, along, progress, now())
        fun cancel(id: String) = sceneCancel(memory, beamKey(id.toByteArray()))
        fun release(id: String) = sceneRelease(memory, beamKey(id.toByteArray()), now())
        fun land(id: String, ok: Boolean) = sceneLand(memory, beamKey(id.toByteArray()), ok, now())

        /** Fills [out]. False when there is nothing to draw. Items land [landY] pixels from the top. */
        fun frame(w: Float, h: Float, cell: Float, landY: Float) = sceneFrame(memory, now(), w, h, cell, landY, out)
    }
}

/** Edge of the receiving screen an item comes in through. The order matches the library. */
enum class Edge(val wire: String) { LEFT("left"), RIGHT("right"), TOP("top"), BOTTOM("bottom") }
