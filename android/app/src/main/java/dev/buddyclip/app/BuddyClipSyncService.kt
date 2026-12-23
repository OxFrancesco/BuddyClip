package dev.buddyclip.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.launch

/** Keeps the connection to the other devices open while the app is in the background. */
class BuddyClipSyncService : Service() {
    private var watching: ConnectivityManager.NetworkCallback? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    override fun onCreate() {
        super.onCreate()
        channels(this)
        watchNetwork()
        scope.launch {
            combine(Transfers.all, onScreen) { all, seen -> if (seen) emptyList() else all }.conflate().collect { all ->
                showSending(all)
                delay(300) // Android drops notifications that change more often
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val row = CopyPromptNotifier.shareRow(this, "Your clipboard")
        val quiet = notification("Your clipboard", STATUS).setPriority(NotificationCompat.PRIORITY_LOW)
            .setStyle(NotificationCompat.DecoratedCustomViewStyle()).setCustomContentView(row).setCustomBigContentView(row).build()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(STATUS_ID, quiet, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(STATUS_ID, quiet)
        }
        if (!SyncRepository.config.value.isPaired) {
            stopSelf()
            return START_NOT_STICKY
        }
        startEngine(this)
        return START_STICKY
    }

    /** For what was sent from another app. In BuddyClip itself, the screen shows it. */
    private fun showSending(all: List<Transfer>) {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        if (all.isEmpty()) return nm.cancel(SENDING_ID)
        val over = all.all { it.isOver }
        val share = (all.share() * 100).toInt()
        val n = notification(all.words(), SENDING).setOngoing(!over).setLargeIcon(all.last().picture)
        if (over) n.setTimeoutAfter(3_000) else n.setProgress(100, share, share == 0)
        runCatching { nm.notify(SENDING_ID, n.build()) }
    }

    override fun onDestroy() {
        scope.cancel()
        watching?.let { runCatching { getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(it) } }
        SyncRepository.stop()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    /**
     * Reconnects when a network or the VPN appears or goes away. Not on every change to one: Android reports
     * those every few seconds, and 0.1.x dropped its connection each time.
     */
    private fun watchNetwork() {
        val cm = getSystemService(ConnectivityManager::class.java) ?: return
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) = SyncRepository.reconnect()
            override fun onLost(network: Network) = SyncRepository.reconnect()
        }
        val any = NetworkRequest.Builder().removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN).build()
        runCatching { cm.registerNetworkCallback(any, callback) }.onSuccess { watching = callback }
    }

    companion object {
        private const val STATUS = "buddyclip_status_v4"
        private const val CLIPS = "buddyclip_clips"
        private const val SENDING = "buddyclip_sending"
        private const val STATUS_ID = 1001
        private const val CLIP_ID = 1002
        private const val SENDING_ID = 1004 // 1003 is CopyPromptNotifier's

        val onScreen = MutableStateFlow(false)

        fun start(context: Context) {
            if (!SyncRepository.config.value.isPaired) return
            // Android may refuse this from the background. The engine then runs without it.
            runCatching { ContextCompat.startForegroundService(context, Intent(context, BuddyClipSyncService::class.java)) }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, BuddyClipSyncService::class.java))
            SyncRepository.stop()
        }

        fun restart(context: Context) {
            stop(context)
            start(context)
        }

        fun startEngine(context: Context) {
            val app = context.applicationContext
            SyncRepository.start { clip, ok -> announce(app, clip, ok) }
        }

        private fun Context.notification(title: String, channel: String): NotificationCompat.Builder {
            val open = PendingIntent.getActivity(
                this, 10, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            return NotificationCompat.Builder(this, channel)
                .setSmallIcon(R.drawable.ic_tile_clipboard)
                .setColor(0xFFE8654F.toInt())
                .setContentTitle(title)
                .setShowWhen(false)
                .setSilent(true)
                .setOnlyAlertOnce(true)
                .setCategory(NotificationCompat.CATEGORY_SERVICE)
                .setContentIntent(open)
        }

        private fun announce(context: Context, clip: Clip, ok: Boolean) {
            if (!SyncRepository.config.value.showClipNotification) return
            val saved = !clip.isText && !clip.isImage
            val copied = ok && SyncRepository.config.value.autoWriteClipboard
            val copy = PendingIntent.getActivity(
                context, 21, Intent(context, CopyClipActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            val title = when {
                saved && ok -> "Saved to Downloads"
                saved -> "Couldn't save a file"
                copied -> "Copied from ${clip.originName}"
                else -> "Tap to copy from ${clip.originName}"
            }
            channels(context)
            val shown: Notification = context.notification(title, CLIPS).setContentText(clip.preview(64)).setAutoCancel(true).setTimeoutAfter(8_000)
                .apply { if (!saved) setContentIntent(copy) }.build()
            runCatching { context.getSystemService(NotificationManager::class.java).notify(CLIP_ID, shown) }
        }

        private fun channels(context: Context) {
            val nm = context.getSystemService(NotificationManager::class.java) ?: return
            listOf("buddyclip_status", "buddyclip_status_v2", "buddyclip_status_v3").forEach(nm::deleteNotificationChannel)
            fun quiet(id: String, name: String, importance: Int, about: String) = NotificationChannel(id, name, importance).apply {
                description = about
                setSound(null, null)
                enableVibration(false)
                setShowBadge(false)
            }
            nm.createNotificationChannel(quiet(STATUS, "Share button", NotificationManager.IMPORTANCE_LOW, "Shares your clipboard without opening BuddyClip. You can turn it off."))
            nm.createNotificationChannel(quiet(SENDING, "Sending", NotificationManager.IMPORTANCE_LOW, "Progress of what you send from other apps"))
            nm.createNotificationChannel(quiet(CLIPS, "Arrivals", NotificationManager.IMPORTANCE_DEFAULT, "When something arrives from another device"))
        }
    }
}
