package dev.buddyclip.app

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.widget.RemoteViews
import androidx.core.app.NotificationCompat

/**
 * Short-lived "Send Clipboard" notification. It is posted when a copy is detected
 * and disappears on its own [PROMPT_DURATION_MS] after the most recent copy.
 */
object CopyPromptNotifier {
    const val PROMPT_DURATION_MS = 10_000L
    private const val CHANNEL_ID = "buddyclip_copy_prompt"
    private const val NOTIFICATION_ID = 1003
    private const val SELF_WRITE_GRACE_MS = 3_000L
    private const val BRAND_CORAL = 0xFFE8654F.toInt()

    private val handler = Handler(Looper.getMainLooper())
    private val cancelRunnable = Runnable { cancelNow(appContext) }

    @Volatile
    private var lastSelfWriteAt = 0L

    @Volatile
    private var appContext: Context? = null

    /** Called right before BuddyClip itself writes to the clipboard. */
    fun markSelfWrite() {
        lastSelfWriteAt = SystemClock.elapsedRealtime()
    }

    fun onCopyDetected(context: Context) {
        if (SystemClock.elapsedRealtime() - lastSelfWriteAt < SELF_WRITE_GRACE_MS) return
        if (!SyncRepository.config.value.isPaired) return
        val ctx = context.applicationContext
        appContext = ctx
        handler.post {
            val nm = ctx.getSystemService(NotificationManager::class.java) ?: return@post
            ensureChannel(nm)
            nm.notify(NOTIFICATION_ID, build(ctx))
            // setTimeoutAfter handles removal; the handler is a backup and restarts the
            // 10s window on every new copy.
            handler.removeCallbacks(cancelRunnable)
            handler.postDelayed(cancelRunnable, PROMPT_DURATION_MS)
        }
    }

    fun cancelNow(context: Context?) {
        val ctx = context ?: return
        handler.removeCallbacks(cancelRunnable)
        ctx.getSystemService(NotificationManager::class.java)?.cancel(NOTIFICATION_ID)
    }

    fun isCopyDetectionEnabled(context: Context): Boolean {
        val enabled = Settings.Secure.getString(
            context.contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
        ) ?: return false
        val me = ComponentName(context, CopyDetectorService::class.java)
        return enabled.split(':').any {
            ComponentName.unflattenFromString(it) == me
        }
    }

    private fun ensureChannel(nm: NotificationManager) {
        if (nm.getNotificationChannel(CHANNEL_ID) != null) return
        nm.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                "Send after copy",
                NotificationManager.IMPORTANCE_DEFAULT,
            ).apply {
                description = "Send Clipboard button shown for 10 seconds after you copy something"
                setSound(null, null)
                enableVibration(false)
                setShowBadge(false)
            },
        )
    }

    /** Shares the clipboard without opening the app. */
    fun shareIntent(ctx: Context): PendingIntent = PendingIntent.getActivity(
        ctx,
        31,
        Intent(ctx, SendClipboardActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        },
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    /** One line with a Share button that is there without unfolding the notification. */
    fun shareRow(ctx: Context, text: String) = RemoteViews(ctx.packageName, R.layout.notification_status).apply {
        setTextViewText(R.id.notif_status_text, text)
        setOnClickPendingIntent(R.id.notif_send_btn, shareIntent(ctx))
    }

    private fun build(ctx: Context) = run {
        val sendIntent = shareIntent(ctx)
        val views = shareRow(ctx, "Send what you copied?")
        NotificationCompat.Builder(ctx, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_tile_clipboard)
            .setColor(BRAND_CORAL)
            .setContentTitle("Send what you copied?")
            .setShowWhen(false)
            .setSilent(true)
            .setOnlyAlertOnce(true)
            .setAutoCancel(true)
            .setTimeoutAfter(PROMPT_DURATION_MS)
            .setContentIntent(sendIntent)
            .setStyle(NotificationCompat.DecoratedCustomViewStyle())
            .setCustomContentView(views)
            .setCustomBigContentView(views)
            .build()
    }
}
