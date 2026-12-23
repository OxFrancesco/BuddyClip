package dev.buddyclip.app

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.core.content.IntentCompat
import java.util.UUID
import kotlin.concurrent.thread

/** "BuddyClip" in the share sheet, and in the menu that appears over selected text. */
class ShareReceiveActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val app = applicationContext
        val text = intent.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT)?.toString()
            ?: intent.getStringExtra(Intent.EXTRA_TEXT)
        val uris: List<Uri> = when (intent.action) {
            Intent.ACTION_SEND -> listOfNotNull(IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java))
            Intent.ACTION_SEND_MULTIPLE -> IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
            else -> emptyList()
        }
        fun say(message: String) = runOnUiThread { Toast.makeText(app, message, Toast.LENGTH_SHORT).show() }
        if (uris.isEmpty()) {
            say((if (text.isNullOrEmpty()) Sent.Empty else SyncRepository.sendText(text)).message())
            finish()
            return
        }
        // Read before finishing: the permission to read a shared file ends with this activity.
        thread {
            val message = send(uris)
            // With BuddyClip open behind this, its own strip shows the progress.
            if (!BuddyClipSyncService.onScreen.value || Transfers.all.value.isEmpty()) say(message)
            finish()
        }
    }

    /** One picture is copied everywhere. Anything else goes to one device as files. */
    private fun send(uris: List<Uri>): String {
        val items = uris.map { SyncRepository.hold(this, it) ?: return "That can't be read, or is larger than 16 MB" }
        items.singleOrNull()?.let { if (it.mime.startsWith("image/")) return SyncRepository.share(it.mime, it.bytes).message() }
        val to = SyncRepository.nearest() ?: SyncRepository.devices.value.firstOrNull { it.canBeam }
            ?: return "No connected device can take files right now"
        for (item in items) {
            val named = if (item.name == null) SyncRepository.Held(item.mime, item.bytes, "Photo.${if (item.mime == "image/png") "png" else "jpg"}") else item
            SyncRepository.beam(to.id, UUID.randomUUID().toString(), named, SyncRepository.expect(to, null, isFile = !item.mime.startsWith("image/")))
        }
        return Sent.Sending(to.name).message()
    }
}
