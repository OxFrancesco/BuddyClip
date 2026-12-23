package dev.buddyclip.app

import android.accessibilityservice.AccessibilityService
import android.os.Build
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityWindowInfo

/**
 * Detects when the user copies something, so the short-lived "Send Clipboard"
 * notification can be shown.
 *
 * Since Android 10, background apps cannot read or observe the clipboard, so this
 * service never touches clipboard contents. It only looks at UI signals that a copy
 * just happened: a tapped "Copy" button, a "Copied" toast/announcement, or the
 * system clipboard overlay window. Sending still goes through SendClipboardActivity,
 * which reads the clipboard only when you tap the button.
 */
class CopyDetectorService : AccessibilityService() {
    private val copyLabels = mutableSetOf("copy", "copia", "copy link", "copia link", "copy text", "copia testo")

    override fun onServiceConnected() {
        super.onServiceConnected()
        runCatching { getString(android.R.string.copy).lowercase().trim() }
            .getOrNull()
            ?.takeIf { it.isNotEmpty() }
            ?.let { copyLabels += it }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        event ?: return
        if (event.packageName?.toString() == packageName) return
        val copied = when (event.eventType) {
            AccessibilityEvent.TYPE_VIEW_CLICKED -> isCopyButton(event)
            AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED -> {
                // Toasts arrive with no Notification parcelable; real notifications are ignored.
                event.parcelableData == null && mentionsCopied(eventText(event))
            }
            AccessibilityEvent.TYPE_ANNOUNCEMENT,
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED,
            -> mentionsCopied(eventText(event))
            // Android 13+ (AOSP) shows a clipboard overlay window after every copy.
            AccessibilityEvent.TYPE_WINDOWS_CHANGED -> {
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.P &&
                    (event.windowChanges and AccessibilityEvent.WINDOWS_CHANGE_ADDED) != 0 &&
                    clipboardOverlayVisible()
            }
            else -> false
        }
        if (copied) CopyPromptNotifier.onCopyDetected(this)
    }

    override fun onInterrupt() = Unit

    private fun eventText(event: AccessibilityEvent): String = buildString {
        event.text?.forEach { append(it).append(' ') }
        event.contentDescription?.let { append(it) }
    }.lowercase()

    private fun isCopyButton(event: AccessibilityEvent): Boolean {
        val labels = buildList {
            event.text?.forEach { add(it.toString()) }
            event.contentDescription?.let { add(it.toString()) }
        }
        return labels.any { raw ->
            val label = raw.lowercase().trim()
            label.length <= 40 && (
                label in copyLabels ||
                    copyLabels.any { label.startsWith("$it ") }
                )
        }
    }

    private fun mentionsCopied(text: String): Boolean {
        if (text.isBlank() || text.length > 200) return false
        return COPIED_HINTS.any { text.contains(it) }
    }

    private fun clipboardOverlayVisible(): Boolean = runCatching {
        windows.any { w: AccessibilityWindowInfo ->
            val title = w.title?.toString()?.lowercase() ?: return@any false
            "clipboard" in title || "appunti" in title
        }
    }.getOrDefault(false)

    companion object {
        // "Copied", "Copied to clipboard", "Link copied", Italian "Copiato negli appunti".
        private val COPIED_HINTS = listOf("copied", "copiat")
    }
}
