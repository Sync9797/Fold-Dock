package app.folddock

import android.app.Notification
import android.os.Handler
import android.os.Looper
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

/** Only records which packages have a clearable notification, for the dots. */
class DotsService : NotificationListenerService() {
    private val main = Handler(Looper.getMainLooper())
    fun sync() {
        val s = if (!Prefs.of(this).getBoolean("dots", true)) emptyMap() else runCatching {
            activeNotifications.filter { it.isClearable && it.notification.flags and Notification.FLAG_GROUP_SUMMARY == 0 }
                .groupingBy { it.packageName }.eachCount()
        }.getOrDefault(emptyMap())
        main.post { Apps.setDots(s, Prefs.of(this).getBoolean("dot_count", false)) }
    }
    override fun onListenerConnected() { live = this; sync() }
    override fun onListenerDisconnected() { live = null; main.post { Apps.setDots(emptyMap(), false) } }
    override fun onNotificationPosted(n: StatusBarNotification?) = sync()
    override fun onNotificationRemoved(n: StatusBarNotification?) = sync()

    companion object { var live: DotsService? = null; private set }
}
