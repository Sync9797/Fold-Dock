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
    private fun counted(): List<Triple<String, String, Ranking>> = runCatching {
        val ranks = currentRanking
        held.mapNotNull { (key, app) ->
            val r = Ranking()
            if (ranks.getRanking(key, r) && r.canShowBadge() && !r.isSuspended && r.importance > NotificationManager.IMPORTANCE_MIN) Triple(key, app, r) else null
        }
    }.getOrDefault(emptyList())

    /**
     * The app each notification that could count belongs to, by the notification's key. Kept up to date one at a time,
     * because asking Android for them all again copies every one, pictures included.
     */
    private val held = LinkedHashMap<String, String>()
    private fun hold(n: StatusBarNotification) { if (could(n)) held[n.key] = Apps.dotKey(n.packageName, n.user) else held -= n.key }
    private fun could(n: StatusBarNotification): Boolean {
        val x = n.notification
        return n.isClearable && x.flags and (Notification.FLAG_GROUP_SUMMARY or Notification.FLAG_FOREGROUND_SERVICE) == 0 &&
            !(x.extras.getCharSequence(Notification.EXTRA_TITLE).isNullOrBlank() && x.extras.getCharSequence(Notification.EXTRA_TEXT).isNullOrBlank())
    }

    /** A download can change its notification several times a second, and each change is told more than once. */
    private var waiting = false
    private fun soon() { if (!waiting) { waiting = true; main.postDelayed({ waiting = false; if (live === this) sync() }, 200) } }

    fun sync() {
        val s = if (!Prefs.of(this).getBoolean("dots", true)) emptyMap() else counted().groupingBy { it.second }.eachCount()
        main.post { Apps.setDots(s, Prefs.of(this).getBoolean("dot_count", false)) }
    }

    fun reasons() = counted().groupBy { it.second }.map { (app, l) ->
        val names = l.map { (_, _, r) -> (r.channel?.name ?: "Notification").toString() + if (r.importance <= NotificationManager.IMPORTANCE_LOW) " (silent)" else "" }
        Why(app, names.distinct().joinToString(", "), l.map { it.first })
    }

    fun clear(keys: List<String>) { runCatching { cancelNotifications(keys.toTypedArray()) } }

    override fun onListenerConnected() {
        live = this; held.clear()
        runCatching { activeNotifications.forEach { hold(it) } }
        sync()
    }
    override fun onListenerDisconnected() { live = null; held.clear(); main.post { Apps.setDots(emptyMap(), false) } }
    override fun onNotificationPosted(n: StatusBarNotification?) { hold(n ?: return); soon() }
    override fun onNotificationRemoved(n: StatusBarNotification?) { held -= (n ?: return).key; soon() }
    override fun onNotificationRankingUpdate(m: RankingMap?) = soon()
    override fun onNotificationChannelModified(pkg: String?, user: UserHandle?, c: NotificationChannel?, how: Int) = soon()

    companion object { var live: DotsService? = null; private set }
}
