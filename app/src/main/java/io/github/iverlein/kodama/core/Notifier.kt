package io.github.iverlein.kodama.core

import android.app.NotificationChannel
import android.app.NotificationChannelGroup
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.Person
import io.github.iverlein.kodama.R
import io.github.iverlein.kodama.ui.MainActivity

/**
 * Notifications: one channel per account, so each service keeps its own sound
 * and importance; one notification per conversation, its recent messages
 * stacked in a MessagingStyle.
 */
object Notifier {
    const val STATUS_CHANNEL = "status"
    const val ALERT_CHANNEL = "alerts"
    const val CAPTCHA_CHANNEL = "captcha"
    const val STATUS_ID = 1
    private const val MAX_LINES = 7

    private val history = HashMap<String, ArrayDeque<Note>>()

    fun channelId(account: Account) = "messages-${account.id}"

    fun ensureBaseChannels(context: Context) {
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(STATUS_CHANNEL, context.getString(R.string.channel_status), NotificationManager.IMPORTANCE_MIN)
                .apply { setShowBadge(false) },
        )
        nm.createNotificationChannel(
            NotificationChannel(ALERT_CHANNEL, context.getString(R.string.channel_alerts), NotificationManager.IMPORTANCE_DEFAULT),
        )
        nm.createNotificationChannel(
            NotificationChannel(CAPTCHA_CHANNEL, context.getString(R.string.channel_captcha), NotificationManager.IMPORTANCE_HIGH),
        )
    }

    fun ensureAccountChannel(context: Context, account: Account) {
        val nm = context.getSystemService(NotificationManager::class.java)
        val connector = Connectors.byId(account.connectorId)
        val group = "account-${account.id}"
        nm.createNotificationChannelGroup(NotificationChannelGroup(group, "${connector?.name ?: account.connectorId} · ${account.label}"))
        nm.createNotificationChannel(
            NotificationChannel(channelId(account), connector?.channelName(context) ?: context.getString(R.string.channel_messages), NotificationManager.IMPORTANCE_HIGH)
                .apply { this.group = group },
        )
    }

    fun removeAccount(context: Context, account: Account) {
        dismissAll(context, account)
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.deleteNotificationChannel(channelId(account))
        nm.deleteNotificationChannelGroup("account-${account.id}")
    }

    private fun notificationId(account: Account, conversationKey: String) = (account.id + "/" + conversationKey).hashCode()

    @Synchronized
    fun post(context: Context, account: Account, note: Note) {
        val nmc = NotificationManagerCompat.from(context)
        if (!nmc.areNotificationsEnabled()) return
        val key = account.id + "/" + note.conversationKey
        val id = notificationId(account, note.conversationKey)
        val nm = context.getSystemService(NotificationManager::class.java)
        // A notification the person swiped away starts a fresh stack.
        if (nm.activeNotifications.none { it.id == id }) history.remove(key)
        val lines = history.getOrPut(key) { ArrayDeque() }
        if (lines.any { it.messageKey == note.messageKey }) return
        lines.addLast(note)
        while (lines.size > MAX_LINES) lines.removeFirst()

        val me = Person.Builder().setName(context.getString(R.string.me)).build()
        val style = NotificationCompat.MessagingStyle(me)
        if (note.conversationTitle != null) {
            style.conversationTitle = note.conversationTitle
            style.isGroupConversation = true
        }
        lines.forEach { style.addMessage(it.text, it.timeMillis, Person.Builder().setName(it.sender).build()) }

        val connector = Connectors.byId(account.connectorId)
        val open = Intent(context, OpenActivity::class.java)
            .putExtra(OpenActivity.EXTRA_PACKAGE, connector?.appPackage)
            .putExtra(OpenActivity.EXTRA_URI, note.openUri)
        val pi = PendingIntent.getActivity(context, id, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

        val n = NotificationCompat.Builder(context, channelId(account))
            .setSmallIcon(R.drawable.ic_stat_kodama)
            .setStyle(style)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setContentIntent(pi)
            .setAutoCancel(true)
            .setWhen(note.timeMillis)
            .setShowWhen(true)
            .setSubText(connector?.name)
            .setOnlyAlertOnce(false)
            .build()
        try {
            nmc.notify(id, n)
        } catch (_: SecurityException) {
            // Notification permission withdrawn between the check and the post.
        }
    }

    @Synchronized
    fun dismiss(context: Context, account: Account, conversationKey: String) {
        history.remove(account.id + "/" + conversationKey)
        NotificationManagerCompat.from(context).cancel(notificationId(account, conversationKey))
    }

    @Synchronized
    fun dismissAll(context: Context, account: Account) {
        val prefix = account.id + "/"
        val keys = history.keys.filter { it.startsWith(prefix) }
        keys.forEach { k ->
            history.remove(k)
            NotificationManagerCompat.from(context).cancel(k.hashCode())
        }
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.activeNotifications.filter { it.notification.channelId == channelId(account) }.forEach { nm.cancel(it.id) }
    }

    @Synchronized
    fun track(context: Context, account: Account, item: Tracked) {
        val nmc = NotificationManagerCompat.from(context)
        if (!nmc.areNotificationsEnabled()) return
        val id = notificationId(account, "track/" + item.key)
        val connector = Connectors.byId(account.connectorId)
        val open = Intent(context, OpenActivity::class.java)
            .putExtra(OpenActivity.EXTRA_PACKAGE, connector?.appPackage)
            .putExtra(OpenActivity.EXTRA_URI, item.openUri)
        val pi = PendingIntent.getActivity(context, id, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val b = NotificationCompat.Builder(context, channelId(account))
            .setSmallIcon(R.drawable.ic_stat_kodama)
            .setContentTitle(item.title)
            .setContentText(item.text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(item.text))
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setContentIntent(pi)
            .setOngoing(item.ongoing)
            .setAutoCancel(!item.ongoing)
            .setOnlyAlertOnce(!item.alert)
            .setWhen(item.timeMillis)
            .setShowWhen(true)
            .setSubText(connector?.name)
        item.progress?.let { (done, all) -> if (all > 0) b.setProgress(all, done.coerceIn(0, all), false) }
        try {
            // Re-posting an unchanged notification with onlyAlertOnce off rings again;
            // a silent update must not, so silent ones keep the flag on.
            nmc.notify(id, b.build())
        } catch (_: SecurityException) {
        }
    }

    fun untrack(context: Context, account: Account, key: String) {
        NotificationManagerCompat.from(context).cancel(notificationId(account, "track/" + key))
    }

    fun captcha(context: Context, account: Account, requestId: Int, title: String) {
        val connector = Connectors.byId(account.connectorId)
        val pi = PendingIntent.getActivity(
            context, ("captcha/" + requestId).hashCode(), CaptchaBroker.intent(context, requestId),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val n = NotificationCompat.Builder(context, CAPTCHA_CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_kodama)
            .setContentTitle(title)
            .setContentText(context.getString(R.string.captcha_text, connector?.name ?: account.connectorId, account.label))
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setContentIntent(pi)
            .setOngoing(true)
            .build()
        try {
            NotificationManagerCompat.from(context).notify(("captcha/" + requestId).hashCode(), n)
        } catch (_: SecurityException) {
        }
    }

    fun captchaDone(context: Context, requestId: Int) {
        NotificationManagerCompat.from(context).cancel(("captcha/" + requestId).hashCode())
    }

    fun status(context: Context, text: String): android.app.Notification {
        val pi = PendingIntent.getActivity(
            context, 0, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(context, STATUS_CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_kodama)
            .setContentTitle(context.getString(R.string.app_name))
            .setContentText(text)
            .setContentIntent(pi)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_DEFERRED)
            .build()
    }

    fun signedOut(context: Context, account: Account) {
        val connector = Connectors.byId(account.connectorId)
        val pi = PendingIntent.getActivity(
            context, 1, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
        )
        val n = NotificationCompat.Builder(context, ALERT_CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_kodama)
            .setContentTitle(context.getString(R.string.signed_out_title, connector?.name ?: account.connectorId))
            .setContentText(context.getString(R.string.signed_out_text, account.label))
            .setContentIntent(pi)
            .setAutoCancel(true)
            .build()
        try {
            NotificationManagerCompat.from(context).notify(("signedout/" + account.id).hashCode(), n)
        } catch (_: SecurityException) {
        }
    }
}
