package ir.ghasedak.app.transfer

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import ir.ghasedak.app.MainActivity
import ir.ghasedak.app.R
import java.util.concurrent.atomic.AtomicInteger

/**
 * Keeps a transfer alive while the screen is off or the app is in the
 * background. Android freezes plain background processes after a while, which
 * is exactly when a long file would otherwise stall.
 *
 * Android starts a foreground service in two steps: [startForegroundService]
 * asks the system to create it, and [onStartCommand] must call
 * [startForeground] within a few seconds or Android kills the app with
 * "Context.startForegroundService() did not then call Service.startForeground()".
 * Stopping the service from the outside before that call happens (which is
 * what used to happen when a send failed instantly, e.g. the peer was not
 * reachable) triggers the very same crash. So the service is only stopped
 * externally once it has actually reached the foreground; otherwise it stops
 * itself right after startForeground() when no transfer needs it anymore.
 */
class TransferService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    private var wifiLock: WifiManager.WifiLock? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Going foreground must be the first thing, before anything else can
        // fail or block.
        val foreground = runCatching {
            createChannel()
            val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            } else {
                0
            }
            ServiceCompat.startForeground(this, NOTIFICATION_ID, buildNotification(), type)
            true
        }.getOrDefault(false)
        if (!foreground) {
            runCatching { ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE) }
            runCatching { stopSelf() }
            return START_NOT_STICKY
        }
        foregroundStarted = true
        acquireWifiLock()
        // The transfer may already have finished (or failed) while the service
        // was starting. Now that startForeground() has been called, stopping
        // is safe.
        if (holders.get() <= 0) {
            runCatching { ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE) }
            stopSelf()
        }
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
        foregroundStarted = false
        runCatching { ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE) }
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

        private val holders = AtomicInteger(0)
        private val lock = Any()

        /** True between a successful startForeground() and onDestroy(). */
        @Volatile
        private var foregroundStarted = false

        /** Reference counted so outgoing and incoming transfers share one notification. */
        fun acquire(context: Context) {
            synchronized(lock) {
                val was = holders.getAndIncrement()
                if (was != 0) return
                val started = runCatching {
                    ContextCompat.startForegroundService(
                        context, Intent(context, TransferService::class.java)
                    )
                }.isSuccess
                if (!started) holders.set(0)
            }
        }

        fun release(context: Context) {
            synchronized(lock) {
                val left = holders.decrementAndGet()
                if (left > 0) return
                holders.set(0)
                // Only stop a service that is already in the foreground.
                // Stopping a service that is still being started makes Android
                // kill the app ("did not then call startForeground()"). In that
                // case onStartCommand() sees holders == 0 and stops the service
                // itself right after startForeground().
                if (foregroundStarted) stop(context)
            }
        }

        private fun stop(context: Context) {
            runCatching { context.stopService(Intent(context, TransferService::class.java)) }
        }
    }
}
