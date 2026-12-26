package app.folddock

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.os.Handler
import android.os.Looper
import android.os.UserHandle
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

/** Only records which apps have a notification worth a dot. What they say is never kept. */
class DotsService : NotificationListenerService() {
    private val main = Handler(Looper.getMainLooper())

    /** Why an app has a dot: the names of the notification types, as the app calls them. */
    class Why(val app: String, val why: String, val keys: List<String>)

    /**
     * The same rules as Android's own launcher, so background notices that never reach the
     * user as a notification don't leave a dot behind.
     */
    private fun counted(): List<Pair<StatusBarNotification, Ranking>> = runCatching {
        val ranks = currentRanking
        activeNotifications.mapNotNull { n ->
            val r = Ranking()
            if (ranks.getRanking(n.key, r) && counts(n, r)) n to r else null
        }
    }.getOrDefault(emptyList())

    private fun counts(n: StatusBarNotification, r: Ranking): Boolean {
        val x = n.notification
        return n.isClearable && x.flags and (Notification.FLAG_GROUP_SUMMARY or Notification.FLAG_FOREGROUND_SERVICE) == 0 &&
            r.canShowBadge() && !r.isSuspended && r.importance > NotificationManager.IMPORTANCE_MIN &&
            !(x.extras.getCharSequence(Notification.EXTRA_TITLE).isNullOrBlank() && x.extras.getCharSequence(Notification.EXTRA_TEXT).isNullOrBlank())
    }

    private val StatusBarNotification.app get() = Apps.dotKey(packageName, user)

    fun sync() {
        val s = if (!Prefs.of(this).getBoolean("dots", true)) emptyMap() else counted().groupingBy { it.first.app }.eachCount()
        main.post { Apps.setDots(s, Prefs.of(this).getBoolean("dot_count", false)) }
    }

    fun reasons() = counted().groupBy { it.first.app }.map { (app, l) ->
        val names = l.map { (_, r) -> (r.channel?.name ?: "Notification").toString() + if (r.importance <= NotificationManager.IMPORTANCE_LOW) " (silent)" else "" }
        Why(app, names.distinct().joinToString(", "), l.map { it.first.key })
    }

    fun clear(keys: List<String>) { runCatching { cancelNotifications(keys.toTypedArray()) } }

    override fun onListenerConnected() { live = this; sync() }
    override fun onListenerDisconnected() { live = null; main.post { Apps.setDots(emptyMap(), false) } }
    override fun onNotificationPosted(n: StatusBarNotification?) = sync()
    override fun onNotificationRemoved(n: StatusBarNotification?) = sync()
    override fun onNotificationRankingUpdate(m: RankingMap?) = sync()
    override fun onNotificationChannelModified(pkg: String?, user: UserHandle?, c: NotificationChannel?, how: Int) = sync()

    companion object { var live: DotsService? = null; private set }
}
