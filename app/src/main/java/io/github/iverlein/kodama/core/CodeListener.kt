package io.github.iverlein.kodama.core

import android.app.Notification
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow

/**
 * Reads a sign-in code from the notification the SMS app shows, while a
 * sign-in waits for one and only then. Android 17 keeps code SMS themselves
 * from apps like Kodama (FILTER_GENERIC_OTP), and Google's SMS Retriever
 * needs Play services.
 */
class CodeListener : NotificationListenerService() {
    override fun onNotificationPosted(sbn: StatusBarNotification) {
        if (!waiting || sbn.packageName == packageName) return
        // A caller's number is not a code, though its last digits look like one.
        if (sbn.notification.category in CALLS) return
        val text = textOf(sbn.notification)
        Codes.codeIn(text)?.let { codes.tryEmit(it) }
    }

    companion object {
        /** Set while the sign-in screen asks for a code. */
        @Volatile
        var waiting = false

        private val CALLS = setOf(Notification.CATEGORY_CALL, Notification.CATEGORY_MISSED_CALL)

        private val codes = MutableSharedFlow<String>(extraBufferCapacity = 4)
        val found: SharedFlow<String> = codes

        fun granted(context: Context): Boolean =
            context.getSystemService(NotificationManager::class.java)
                .isNotificationListenerAccessGranted(ComponentName(context, CodeListener::class.java))

        fun component(context: Context) = ComponentName(context, CodeListener::class.java)

        private fun textOf(n: Notification): String {
            val e = n.extras
            val parts = mutableListOf<CharSequence?>(
                e.getCharSequence(Notification.EXTRA_TITLE),
                e.getCharSequence(Notification.EXTRA_TEXT),
                e.getCharSequence(Notification.EXTRA_BIG_TEXT),
            )
            e.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)?.let { parts += it }
            @Suppress("DEPRECATION")
            e.getParcelableArray(Notification.EXTRA_MESSAGES)?.forEach { m ->
                (m as? android.os.Bundle)?.getCharSequence("text")?.let { parts += it }
            }
            return parts.filterNotNull().joinToString("\n")
        }
    }
}

/** Finds a sign-in code in a message. */
object Codes {
    private val CODE = Regex("""(?<![\d+])(\d{4,8})(?!\d)""")

    /** A phone number written in groups: "+1 714-555-0123", "(714) 555-0123". */
    private val PHONE = Regex("""(?:\+|\()\d[\d ().\u00a0-]{6,}\d""")

    fun codeIn(text: String): String? = CODE.find(PHONE.replace(text, " "))?.groupValues?.get(1)
}
