package cloud.yhlee.rider

import android.content.Context
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit

/**
 * Ultra-low-power periodic mail check (15-min WorkManager) for Power-save mode.
 */
class MailCheckWorker(
    context: Context,
    params: WorkerParameters
) : Worker(context, params) {

    override fun doWork(): Result {
        val store = SecureStore(applicationContext)
        if (!store.isMailConnected() || store.getMailAlertMode() != SecureStore.MAIL_MODE_POWERSAVE) {
            return Result.success()
        }

        val serverUrl = store.getMailServerUrl()
        val res = MailPushClient.pollNewMail(serverUrl, store.getMailPushToken(), store.getMailCursor())
        if (res.unauthorized) {
            store.clearMailPush()
            cancelPeriodic(applicationContext)
            return Result.success()
        }
        if (res.ok) {
            if (res.cursor.isNotBlank()) {
                store.setMailCursor(res.cursor)
            }
            if (res.messages.isNotEmpty()) {
                MailNotifier.notifyNewMessages(applicationContext, serverUrl, res.messages)
            }
        }
        return Result.success()
    }

    companion object {
        private const val WORK_NAME = "yhlee_mail_periodic_check"

        fun schedulePeriodic(context: Context) {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()
            val req = PeriodicWorkRequestBuilder<MailCheckWorker>(15, TimeUnit.MINUTES)
                .setConstraints(constraints)
                .build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                WORK_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                req
            )
        }

        fun cancelPeriodic(context: Context) {
            WorkManager.getInstance(context).cancelUniqueWork(WORK_NAME)
        }
    }
}
