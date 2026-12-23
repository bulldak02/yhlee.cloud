package cloud.yhlee.rider

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.content.ContextCompat
import okhttp3.Call
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Lightweight Foreground Service maintaining a real-time SSE connection to
 * `https://mail.yhlee.cloud/api/push/stream` for 1-3s instant new-mail alerts.
 */
class MailPushService : Service() {

    private val running = AtomicBoolean(false)
    private val activeCall = AtomicReference<Call?>(null)
    private var workerThread: Thread? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val store = SecureStore(applicationContext)
        if (!store.isMailConnected() || store.getMailAlertMode() != SecureStore.MAIL_MODE_REALTIME) {
            stopSelf()
            return START_NOT_STICKY
        }

        val notif = MailNotifier.buildForegroundNotification(applicationContext, store.getMailEmail())
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                MailNotifier.FOREGROUND_NOTIF_ID,
                notif,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        } else {
            startForeground(MailNotifier.FOREGROUND_NOTIF_ID, notif)
        }

        if (running.compareAndSet(false, true)) {
            workerThread = Thread({ runLoop() }, "MailPushSseThread").apply {
                isDaemon = true
                start()
            }
        }
        return START_STICKY
    }

    private fun runLoop() {
        val store = SecureStore(applicationContext)
        var backoffMs = 3_000L

        while (running.get()) {
            if (!store.isMailConnected() || store.getMailAlertMode() != SecureStore.MAIL_MODE_REALTIME) {
                break
            }
            val serverUrl = store.getMailServerUrl()
            val token = store.getMailPushToken()
            val cursor = store.getMailCursor()

            val code = MailPushClient.streamOnce(
                serverUrl = serverUrl,
                token = token,
                cursor = cursor,
                shouldContinue = { running.get() },
                onCursor = { newCur -> store.setMailCursor(newCur) },
                onMessages = { msgs ->
                    if (running.get()) {
                        MailNotifier.notifyNewMessages(applicationContext, serverUrl, msgs)
                    }
                },
                onCallCreated = { call -> activeCall.set(call) }
            )

            if (!running.get()) break

            when (code) {
                0 -> {
                    // Clean 240s server cycle -> reconnect seamlessly
                    backoffMs = 3_000L
                    sleepQuietly(2_000L)
                }
                401 -> {
                    // Token revoked on server -> stop retrying
                    store.clearMailPush()
                    break
                }
                else -> {
                    sleepQuietly(backoffMs)
                    backoffMs = (backoffMs * 2).coerceAtMost(60_000L)
                }
            }
        }
        running.set(false)
        stopSelf()
    }

    private fun sleepQuietly(ms: Long) {
        try {
            Thread.sleep(ms)
        } catch (_: InterruptedException) {
        }
    }

    override fun onDestroy() {
        running.set(false)
        activeCall.getAndSet(null)?.cancel()
        workerThread?.interrupt()
        workerThread = null
        super.onDestroy()
    }

    companion object {
        fun start(context: Context) {
            try {
                val intent = Intent(context, MailPushService::class.java)
                ContextCompat.startForegroundService(context, intent)
            } catch (_: Exception) {
                // OEM background start restriction fallback: next app open or WorkManager will recover
            }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, MailPushService::class.java))
        }
    }
}
