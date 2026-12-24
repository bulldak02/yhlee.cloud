package cloud.yhlee.rider

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action == Intent.ACTION_BOOT_COMPLETED) {
            val store = SecureStore(context.applicationContext)
            MailNotifier.applyAlertMode(context.applicationContext, store)
            AppUpdater.scheduleBackgroundChecks(context.applicationContext)
        }
    }
}
