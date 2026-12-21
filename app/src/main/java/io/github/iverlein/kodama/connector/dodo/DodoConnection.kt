package io.github.iverlein.kodama.connector.dodo

import android.content.Context
import io.github.iverlein.kodama.R
import io.github.iverlein.kodama.core.Account
import io.github.iverlein.kodama.core.Connection
import io.github.iverlein.kodama.core.LinkState
import io.github.iverlein.kodama.core.Sink
import io.github.iverlein.kodama.core.Tracked
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

/**
 * Looks at the account's orders: every 15 s while one is under way, every
 * minute for a scheduled one, every two minutes otherwise. Each order has one
 * notification, updated in place and ringing when its state changes.
 */
class DodoConnection(
    private val context: Context,
    private val account: Account,
    private val sink: Sink,
) : Connection {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val kicks = Channel<Unit>(Channel.CONFLATED)
    private var extras = JSONObject(account.extras.toString())
    private val api = DodoApi(
        baseUrl = extras.optString(DodoConnector.BASE_URL),
        countryCode = extras.optString(DodoConnector.COUNTRY),
        deviceId = extras.optString(DodoConnector.DEVICE_ID),
        language = extras.optString(DodoConnector.LANGUAGE).ifEmpty { DodoConnector.language() },
        token = account.secret,
    )

    override fun start() {
        scope.launch { loop() }
    }

    override fun stop() {
        scope.cancel()
    }

    override fun kick() {
        kicks.trySend(Unit)
    }

    private suspend fun loop() {
        var failures = 0
        while (scope.isActive) {
            val wait = try {
                val orders = DodoConnector.withCaptcha({ c ->
                    sink.state(LinkState.WAITING, context.getString(R.string.captcha_waiting))
                    sink.captcha(c)
                }) { v -> api.orders(v) }
                sink.state(LinkState.CONNECTED)
                failures = 0
                show(orders)
                DodoRules.pollSeconds(orders.map { it.state })
            } catch (_: DodoApi.Unauthorized) {
                sink.state(LinkState.SIGNED_OUT)
                return
            } catch (_: DodoApi.Blocked) {
                failures++
                sink.state(LinkState.WAITING, context.getString(R.string.dodo_blocked_poll))
                minOf(600L, 60L shl minOf(failures, 3))
            } catch (_: DodoConnector.CaptchaClosed) {
                sink.state(LinkState.WAITING, context.getString(R.string.captcha_closed))
                300L
            } catch (e: Exception) {
                failures++
                sink.state(LinkState.WAITING, e.message)
                minOf(300L, 15L shl minOf(failures, 5))
            }
            withTimeoutOrNull(wait * 1000) { kicks.receive() }
        }
    }

    private fun show(orders: List<DodoApi.Order>) {
        val seenJson = extras.optJSONObject(DodoConnector.SEEN) ?: JSONObject()
        val before = seenJson.keys().asSequence().associateWith { seenJson.optInt(it) }
        val (actions, seen) = DodoRules.diff(before, orders.map { it.id to it.state })
        val byId = orders.associateBy { it.id }
        for (a in actions) when (a) {
            is DodoRules.Action.Drop -> sink.untrack(a.id)
            is DodoRules.Action.Show -> byId[a.id]?.let { o -> sink.track(tracked(o, a.alert)) }
        }
        if (seen != before) {
            extras.put(DodoConnector.SEEN, JSONObject(seen as Map<*, *>))
            sink.saveExtras(extras)
        }
    }

    private fun tracked(o: DodoApi.Order, alert: Boolean): Tracked {
        val title = listOf(o.title.ifEmpty { stateText(o.state) }, context.getString(R.string.dodo_order_number, o.number))
            .joinToString(" · ")
        val text = listOf(o.subtitle, o.body).filter { it.isNotBlank() }.joinToString("\n").ifEmpty { stateText(o.state) }
        val bars = if (o.totalBars > 0 && !DodoRules.finished(o.state)) o.finishedBars to o.totalBars else null
        return Tracked(
            key = o.id,
            title = title,
            text = text,
            progress = bars,
            ongoing = DodoRules.underWay(o.state),
            alert = alert,
            timeMillis = System.currentTimeMillis(),
        )
    }

    private fun stateText(state: Int): String = context.getString(
        when (state) {
            DodoRules.ACCEPTED -> R.string.dodo_accepted
            DodoRules.DEFERRED_DELIVERY, DodoRules.DEFERRED_CARRYOUT, DodoRules.DEFERRED_CARRYOUT_COOKING -> R.string.dodo_scheduled
            DodoRules.COOKING -> R.string.dodo_cooking
            DodoRules.PACKING -> R.string.dodo_packing
            DodoRules.READY_FOR_CARRYOUT -> R.string.dodo_ready
            DodoRules.ON_THE_WAY -> R.string.dodo_on_the_way
            DodoRules.COURIER_LATE -> R.string.dodo_arriving
            DodoRules.COMPLETED -> R.string.dodo_completed
            DodoRules.CANCELLED -> R.string.dodo_cancelled
            else -> R.string.dodo_order
        },
    )
}
