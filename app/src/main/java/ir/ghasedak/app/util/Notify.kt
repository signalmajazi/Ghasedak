package ir.ghasedak.app.util

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import ir.ghasedak.app.MainActivity
import ir.ghasedak.app.R

/**
 * User facing notifications: "a file arrived" with a tap-to-open action, and
 * "someone wants to send you something" when the app is in the background.
 */
object Notify {

    private const val CHANNEL_FILES = "ghasedak_files"
    private const val CHANNEL_REQUESTS = "ghasedak_requests"
    private const val CHANNEL_PROGRESS = "ghasedak_progress"
    private val lastProgressAt = java.util.concurrent.ConcurrentHashMap<String, Long>()

    private fun ensureChannels(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_PROGRESS) == null) {
            manager.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_PROGRESS,
                    "پیشرفت انتقال",
                    NotificationManager.IMPORTANCE_LOW
                ).apply { description = "نمایش درصد ارسال و دریافت فایل‌ها" }
            )
        }
        if (manager.getNotificationChannel(CHANNEL_FILES) == null) {
            manager.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_FILES,
                    "فایل‌های دریافتی",
                    NotificationManager.IMPORTANCE_DEFAULT
                ).apply { description = "اعلان وقتی فایلی دریافت شد" }
            )
        }
        if (manager.getNotificationChannel(CHANNEL_REQUESTS) == null) {
            manager.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_REQUESTS,
                    "درخواست‌های دریافت",
                    NotificationManager.IMPORTANCE_HIGH
                ).apply { description = "اعلان وقتی دستگاهی می‌خواهد فایل بفرستد" }
            )
        }
    }

    private fun openApp(context: Context): PendingIntent = PendingIntent.getActivity(
        context,
        0,
        Intent(context, MainActivity::class.java).addFlags(
            Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        ),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )

    /** Tells the user a file landed, and lets them open it with one tap. */
    fun received(context: Context, name: String, location: String, mime: String) {
        runCatching {
            ensureChannels(context)
            val view = PublicStore.uriOf(context, location)?.let { uri ->
                PendingIntent.getActivity(
                    context,
                    location.hashCode(),
                    Intent(Intent.ACTION_VIEW).apply {
                        setDataAndType(uri, mime.ifBlank { "application/octet-stream" })
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                    },
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
            }
            val folder = PublicStore.describeLocation(location, mime)
            val notification = NotificationCompat.Builder(context, CHANNEL_FILES)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle("دریافت شد: $name")
                .setContentText(if (folder != null) "ذخیره در $folder" else "برای باز کردن ضربه بزن")
                .setContentIntent(view ?: openApp(context))
                .setAutoCancel(true)
                .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                .build()
            NotificationManagerCompat.from(context).notify(name.hashCode() xor location.hashCode(), notification)
        }
    }

    /** A device wants to send files and the app is not on screen. */
    fun incomingRequest(context: Context, id: String, peerName: String, title: String) {
        runCatching {
            ensureChannels(context)
            val notification = NotificationCompat.Builder(context, CHANNEL_REQUESTS)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle("درخواست دریافت")
                .setContentText("$peerName می‌خواهد بفرستد: $title")
                .setContentIntent(openApp(context))
                .setAutoCancel(true)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .build()
            NotificationManagerCompat.from(context).notify(requestId(id), notification)
        }
    }

    fun cancelIncomingRequest(context: Context, id: String) {
        runCatching { NotificationManagerCompat.from(context).cancel(requestId(id)) }
    }

    /** A device wants to pair with us (needs a tap on "allow" inside the app). */
    fun incomingPairing(context: Context, id: String, peerName: String) {
        runCatching {
            ensureChannels(context)
            val notification = NotificationCompat.Builder(context, CHANNEL_REQUESTS)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle("درخواست اتصال")
                .setContentText("$peerName می‌خواهد وصل شود؛ برای پذیرش، قاصدک را باز کن")
                .setContentIntent(openApp(context))
                .setAutoCancel(true)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .build()
            NotificationManagerCompat.from(context).notify(pairingId(id), notification)
        }
    }

    fun cancelIncomingPairing(context: Context, id: String) {
        runCatching { NotificationManagerCompat.from(context).cancel(pairingId(id)) }
    }

    /** Live progress bar in the notification shade for an active transfer. */
    fun transferProgress(
        context: Context,
        id: String,
        name: String,
        done: Long,
        total: Long,
        incoming: Boolean,
        speedText: String
    ) {
        runCatching {
            ensureChannels(context)
            val now = System.currentTimeMillis()
            val last = lastProgressAt[id] ?: 0L
            val finished = total > 0 && done >= total
            if (!finished && now - last < 450) return
            lastProgressAt[id] = now
            val pct = if (total <= 0) 0 else ((done * 100) / total).toInt().coerceIn(0, 100)
            val verb = if (incoming) "در حال دریافت" else "در حال ارسال"
            val notification = NotificationCompat.Builder(context, CHANNEL_PROGRESS)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle("$verb: $name")
                .setContentText("$pct٪" + if (speedText.isNotBlank()) " · $speedText" else "")
                .setProgress(100, pct, total <= 0)
                .setOnlyAlertOnce(true)
                .setOngoing(!finished)
                .setSilent(true)
                .setContentIntent(openApp(context))
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .build()
            NotificationManagerCompat.from(context).notify(progressId(id), notification)
        }
    }

    fun cancelProgress(context: Context, id: String) {
        lastProgressAt.remove(id)
        runCatching { NotificationManagerCompat.from(context).cancel(progressId(id)) }
    }

    private fun requestId(id: String): Int = 0x5200 + (id.hashCode() and 0xFFF)
    private fun pairingId(id: String): Int = 0x5300 + (id.hashCode() and 0xFFF)
    private fun progressId(id: String): Int = 0x5400 + (id.hashCode() and 0xFFF)
}
