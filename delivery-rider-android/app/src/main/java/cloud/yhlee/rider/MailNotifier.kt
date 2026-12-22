package cloud.yhlee.rider

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat

object MailNotifier {
    const val CHANNEL_MAIL_ALERTS = "yhlee_mail_alerts"
    const val CHANNEL_MAIL_SERVICE = "yhlee_mail_service"
    const val FOREGROUND_NOTIF_ID = 4100

    private const val PREF_SEEN = "mail_seen_ids"
    private const val KEY_SEEN_LIST = "seen_csv"

    fun ensureChannels(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

        val alertChannel = NotificationChannel(
            CHANNEL_MAIL_ALERTS,
            "yhlee.cloud 새 메일 알림",
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = "웹메일에 새 메일이 도착하면 즉시 알려줍니다."
            enableVibration(true)
            setShowBadge(true)
        }
        nm.createNotificationChannel(alertChannel)

        val svcChannel = NotificationChannel(
            CHANNEL_MAIL_SERVICE,
            "실시간 메일 알림 연결 상태",
            NotificationManager.IMPORTANCE_MIN
        ).apply {
            description = "실시간(1~3초) 메일 알림을 유지하기 위한 조용한 상태 표시"
            setShowBadge(false)
            enableLights(false)
            enableVibration(false)
        }
        nm.createNotificationChannel(svcChannel)
    }

    fun buildForegroundNotification(context: Context, email: String): Notification {
        ensureChannels(context)
        val openAppIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val pi = PendingIntent.getActivity(
            context,
            0,
            openAppIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(context, CHANNEL_MAIL_SERVICE)
            .setSmallIcon(android.R.drawable.ic_dialog_email)
            .setContentTitle("yhlee.cloud 실시간 메일 알림")
            .setContentText("$email · 실시간 수신 대기 중")
            .setOngoing(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setContentIntent(pi)
            .build()
    }

    @Synchronized
    fun notifyNewMessages(context: Context, serverUrl: String, messages: List<MailAlertItem>): Int {
        if (messages.isEmpty()) return 0
        ensureChannels(context)

        val prefs = context.getSharedPreferences(PREF_SEEN, Context.MODE_PRIVATE)
        val seen = prefs.getString(KEY_SEEN_LIST, "")
            ?.split('\n')
            ?.filter { it.isNotBlank() }
            ?.toMutableList()
            ?: mutableListOf()
        val seenSet = seen.toMutableSet()

        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        var shown = 0

        for (item in messages) {
            if (item.id.isNotBlank() && seenSet.contains(item.id)) {
                continue
            }
            if (item.id.isNotBlank()) {
                seen.add(item.id)
                seenSet.add(item.id)
            }

            val openMail = Intent(Intent.ACTION_VIEW, Uri.parse(serverUrl.trimEnd('/') + "/inbox"))
            val pi = PendingIntent.getActivity(
                context,
                (item.id.hashCode() and 0x7fffffff),
                openMail,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val notif = NotificationCompat.Builder(context, CHANNEL_MAIL_ALERTS)
                .setSmallIcon(android.R.drawable.ic_dialog_email)
                .setContentTitle("📬 ${item.from}")
                .setContentText(item.subject)
                .setStyle(NotificationCompat.BigTextStyle().bigText(item.subject))
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setCategory(NotificationCompat.CATEGORY_EMAIL)
                .setAutoCancel(true)
                .setContentIntent(pi)
                .build()

            val nid = 4200 + ((item.id.hashCode() and 0x7fffffff) % 1000)
            nm.notify(nid, notif)
            shown++
        }

        // Keep only latest 60 seen message IDs
        while (seen.size > 60) {
            seen.removeAt(0)
        }
        prefs.edit().putString(KEY_SEEN_LIST, seen.joinToString("\n")).apply()
        return shown
    }

    fun applyAlertMode(context: Context, store: SecureStore) {
        val appCtx = context.applicationContext
        if (!store.isMailConnected()) {
            MailPushService.stop(appCtx)
            MailCheckWorker.cancelPeriodic(appCtx)
            return
        }
        when (store.getMailAlertMode()) {
            SecureStore.MAIL_MODE_REALTIME -> {
                MailCheckWorker.cancelPeriodic(appCtx)
                MailPushService.start(appCtx)
            }
            SecureStore.MAIL_MODE_POWERSAVE -> {
                MailPushService.stop(appCtx)
                MailCheckWorker.schedulePeriodic(appCtx)
            }
            else -> {
                MailPushService.stop(appCtx)
                MailCheckWorker.cancelPeriodic(appCtx)
            }
        }
    }
}
