package cloud.yhlee.rider

import android.content.Context
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

class RetryWorker(appContext: Context, params: WorkerParameters) : Worker(appContext, params) {

    override fun doWork(): Result {
        val outcome = drainQueue(applicationContext)
        return if (outcome.remaining == 0) {
            cancelPeriodic(applicationContext)
            Result.success()
        } else {
            Result.success()
        }
    }

    data class DrainOutcome(val sent: Int, val remaining: Int, val serverOffline: Boolean)

    companion object {
        private const val WORK_NAME = "fuel_delivery_retry_2h"

        fun schedulePeriodic(context: Context) {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()

            val req = PeriodicWorkRequestBuilder<RetryWorker>(2, TimeUnit.HOURS)
                .setConstraints(constraints)
                .build()

            WorkManager.getInstance(context.applicationContext).enqueueUniquePeriodicWork(
                WORK_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                req
            )
        }

        fun cancelPeriodic(context: Context) {
            WorkManager.getInstance(context.applicationContext).cancelUniqueWork(WORK_NAME)
        }

        fun drainQueue(context: Context): DrainOutcome {
            val store = SecureStore(context)
            val db = QueueDbHelper(context)
            val pending = db.listPending()
            if (pending.isEmpty() || !store.isLoggedIn()) {
                return DrainOutcome(sent = 0, remaining = pending.size, serverOffline = false)
            }

            val serverUrl = store.getServerUrl()
            if (!ApiClient.checkHealth(serverUrl)) {
                return DrainOutcome(sent = 0, remaining = pending.size, serverOffline = true)
            }

            val token = store.getWebhookToken()
            val nowStr = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.KOREA).format(Date())
            var sentCount = 0

            for (item in pending) {
                val category = if (item.endpoint == "/api/webhook/fuel") "주유(재전송)" else "배달(재전송)"
                when (val res = ApiClient.sendWebhook(serverUrl, item.endpoint, token, item.payloadJson)) {
                    is WebhookSendResult.Sent -> {
                        db.deletePending(item.id)
                        sentCount++
                        val msg = when {
                            res.excludedAsCar -> "자동차 주유(2만원 이상) 자동 제외"
                            res.duplicate -> "중복 알림 무시"
                            res.reason != null -> res.reason
                            else -> "재전송 등록 완료"
                        }
                        db.addLog(category, res.status, msg, nowStr)
                    }
                    is WebhookSendResult.BadPayload -> {
                        db.deletePending(item.id)
                        db.addLog(category, "ignored", res.message, nowStr)
                    }
                    is WebhookSendResult.AuthFailed -> {
                        db.markRetryFailed(item.id, res.message)
                        db.addLog(category, "auth_error", res.message, nowStr)
                        break
                    }
                    is WebhookSendResult.RetryableFailure -> {
                        db.markRetryFailed(item.id, res.message)
                        break
                    }
                }
            }

            if (sentCount > 0) {
                RiderAccessibilityService.notifyServerSynced()
            }
            return DrainOutcome(sent = sentCount, remaining = db.pendingCount(), serverOffline = false)
        }
    }
}
