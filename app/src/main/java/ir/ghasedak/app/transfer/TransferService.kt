package ir.ghasedak.app.transfer

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import ir.ghasedak.app.MainActivity
import ir.ghasedak.app.R

/**
 * Keeps a transfer alive while the screen is off or the app is in the
 * background. Android freezes plain background processes after a while, which
 * is exactly when a long file would otherwise stall.
 */
class TransferService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    private var wifiLock: WifiManager.WifiLock? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Android kills the app if a foreground service does not call
        // startForeground() within a few seconds. If becoming foreground is
        // refused (e.g. Android 12+ background-start restrictions), stop the
        // service right away instead of leaving it hanging.
        val foreground = runCatching {
            createChannel()
            startForeground(NOTIFICATION_ID, buildNotification())
            true
        }.getOrDefault(false)
        if (!foreground) {
            runCatching { stopSelf() }
            return START_NOT_STICKY
        }
        acquireWifiLock()
        return START_NOT_STICKY
    }

    /**
     * Keeps the Wi-Fi radio awake while bytes are moving; without this the
     * link can sleep as soon as the screen turns off and a long file stalls.
     */
    private fun acquireWifiLock() {
        if (wifiLock?.isHeld == true) return
        runCatching {
            val manager = applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            val lock = manager?.createWifiLock(
                WifiManager.WIFI_MODE_FULL_HIGH_PERF,
                "ghasedak:transfer"
            )
            lock?.setReferenceCounted(false)
            lock?.acquire()
            wifiLock = lock
        }
    }

    override fun onDestroy() {
        runCatching { wifiLock?.release() }
        wifiLock = null
        super.onDestroy()
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "انتقال فایل",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "وضعیت ارسال و دریافت فایل روی شبکهٔ محلی"
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    private fun buildNotification(): Notification {
        val open = android.app.PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            ),
            android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("قاصدک")
            .setContentText("در حال انتقال فایل روی شبکهٔ محلی")
            .setContentIntent(open)
            .setOngoing(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    companion object {
        private const val CHANNEL_ID = "ghasedak_transfer"
        private const val NOTIFICATION_ID = 41

        private val holders = java.util.concurrent.atomic.AtomicInteger(0)
        private val lock = Any()

        /** Reference counted so outgoing and incoming transfers share one notification. */
        fun acquire(context: Context) {
            val shouldStart = synchronized(lock) {
                val previous = holders.getAndIncrement()
                previous == 0
            }
            if (!shouldStart) return
            val started = runCatching {
                ContextCompat.startForegroundService(
                    context, Intent(context, TransferService::class.java)
                )
            }.isSuccess
            if (!started) {
                synchronized(lock) {
                    if (holders.decrementAndGet() < 0) holders.set(0)
                }
            }
        }

        fun release(context: Context) {
            val shouldStop = synchronized(lock) {
                val left = holders.decrementAndGet()
                if (left <= 0) {
                    holders.set(0)
                    true
                } else false
            }
            if (shouldStop) stop(context)
        }

        private fun stop(context: Context) {
            runCatching { context.stopService(Intent(context, TransferService::class.java)) }
        }
    }
}
