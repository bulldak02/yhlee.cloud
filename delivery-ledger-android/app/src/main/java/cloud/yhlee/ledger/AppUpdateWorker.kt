package cloud.yhlee.ledger

import android.content.Context
import androidx.work.Worker
import androidx.work.WorkerParameters

class AppUpdateWorker(appContext: Context, params: WorkerParameters) : Worker(appContext, params) {
    override fun doWork(): Result {
        return when (AppUpdater.checkAndDownload(applicationContext, force = true)) {
            is UpdateCheckOutcome.Error -> if (runAttemptCount < 2) Result.retry() else Result.success()
            else -> Result.success()
        }
    }
}
