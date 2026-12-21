package io.github.iverlein.kodama.core

import android.content.Context
import android.content.Intent
import io.github.iverlein.kodama.ui.CaptchaActivity
import kotlinx.coroutines.CompletableDeferred
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * Hands a captcha to the screen that shows it and the token back to whoever
 * waits for it: the sign-in screen opens it at once, a background connection
 * through a notification the person taps.
 */
object CaptchaBroker {
    class Request(val id: Int, val title: String, val challenge: Captcha) {
        val result = CompletableDeferred<String?>()
    }

    private val next = AtomicInteger(1)
    private val pending = ConcurrentHashMap<Int, Request>()

    fun get(id: Int): Request? = pending[id]

    fun finish(id: Int, token: String?) {
        pending.remove(id)?.result?.complete(token)
    }

    /** From a visible screen: opens the captcha now. */
    suspend fun solveNow(context: Context, title: String, challenge: Captcha): String? {
        val r = Request(next.getAndIncrement(), title, challenge)
        pending[r.id] = r
        context.startActivity(intent(context, r.id).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        return try {
            r.result.await()
        } finally {
            pending.remove(r.id)
        }
    }

    /** From the background: asks by a notification and waits as long as it takes. */
    suspend fun solveLater(context: Context, account: Account, title: String, challenge: Captcha): String? {
        val r = Request(next.getAndIncrement(), title, challenge)
        pending[r.id] = r
        Notifier.captcha(context, account, r.id, title)
        return try {
            r.result.await()
        } finally {
            pending.remove(r.id)
            Notifier.captchaDone(context, r.id)
        }
    }

    fun intent(context: Context, id: Int): Intent =
        Intent(context, CaptchaActivity::class.java).putExtra(CaptchaActivity.EXTRA_ID, id)
}
