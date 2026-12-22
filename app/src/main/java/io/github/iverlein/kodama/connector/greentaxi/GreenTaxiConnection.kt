package io.github.iverlein.kodama.connector.greentaxi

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
 * Asks Green Taxi every [IDLE] seconds whether an order is under way; while
 * one is, every [ACTIVE] seconds. The server names no pace of its own, so the
 * cadence is fixed and only quickened while a ride is under way. Each order has
 * one notification, updated in place and ringing when its state changes.
 */
class GreenTaxiConnection(
    private val context: Context,
    private val account: Account,
    private val sink: Sink,
) : Connection {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val kicks = Channel<Unit>(Channel.CONFLATED)
    private var extras = JSONObject(account.extras.toString())
    private val api = GreenTaxiApi(
        appId = extras.optString(GreenTaxiConnector.APP_ID),
        deviceId = extras.optString(GreenTaxiConnector.DEVICE_ID),
        tmKey = extras.optString(GreenTaxiConnector.TM_KEY).ifEmpty { null },
        token = account.secret.ifEmpty { null },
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
                val underWay = look()
                sink.state(LinkState.CONNECTED)
                failures = 0
                if (underWay) ACTIVE else IDLE
            } catch (_: GreenTaxiApi.Unauthorized) {
                sink.state(LinkState.SIGNED_OUT)
                return
            } catch (e: Exception) {
                failures++
                sink.state(LinkState.WAITING, e.message)
                minOf(300L, 15L shl minOf(failures, 5))
            }
            withTimeoutOrNull(wait * 1000) { kicks.receive() }
        }
    }

    /** One look at the orders; true while one is under way. */
    private fun look(): Boolean {
        val seenJson = extras.optJSONObject(GreenTaxiConnector.SEEN) ?: JSONObject()
        val before = seenJson.keys().asSequence().associateWith { seenJson.optString(it) }
        val orders = api.existingOrders(null)
        show(before, orders.orders)
        return orders.orders.any { !GreenTaxiRules.finished(it.second) }
    }

    private fun show(before: Map<String, String>, now: List<Pair<String, String>>) {
        val (actions, seen) = GreenTaxiRules.diff(before, now)
        for (a in actions) when (a) {
            is GreenTaxiRules.Action.Drop -> sink.untrack(a.id)
            is GreenTaxiRules.Action.Show -> sink.track(tracked(a.id, seen[a.id] ?: continue, a.alert))
        }
        if (seen != before) {
            extras.put(GreenTaxiConnector.SEEN, JSONObject(seen as Map<*, *>))
            sink.saveExtras(extras)
        }
    }

    private fun tracked(id: String, state: String, alert: Boolean): Tracked {
        val done = GreenTaxiRules.finished(state)
        return Tracked(
            key = id,
            title = context.getString(R.string.greentaxi_order),
            text = stateText(state),
            progress = null,
            ongoing = !done,
            alert = alert,
            timeMillis = System.currentTimeMillis(),
        )
    }

    private fun stateText(state: String): String = context.getString(
        when (state) {
            GreenTaxiRules.NEW -> R.string.greentaxi_new
            GreenTaxiRules.WAITING_CONFIRM -> R.string.greentaxi_waiting_confirm
            GreenTaxiRules.WAITING_HOLD -> R.string.greentaxi_waiting_hold
            GreenTaxiRules.IN_QUEUE -> R.string.greentaxi_in_queue
            GreenTaxiRules.PAY_TYPE_DEFINED -> R.string.greentaxi_pay_type_defined
            GreenTaxiRules.CALC_COMPLETED -> R.string.greentaxi_calc_completed
            GreenTaxiRules.CREW_ASSIGNED -> R.string.greentaxi_crew_assigned
            GreenTaxiRules.CREW_AT_PLACE -> R.string.greentaxi_crew_at_place
            GreenTaxiRules.MOVING_TO_SOURCE -> R.string.greentaxi_moving_to_source
            GreenTaxiRules.CLIENT_INSIDE -> R.string.greentaxi_client_inside
            GreenTaxiRules.DRIVER_REFUSED -> R.string.greentaxi_driver_refused
            GreenTaxiRules.ABORTED -> R.string.greentaxi_aborted
            GreenTaxiRules.FINISHED -> R.string.greentaxi_finished
            else -> R.string.greentaxi_order
        },
    )

    private companion object {
        /** Seconds between looks while no order is under way. */
        const val IDLE = 120L

        /** Seconds between looks while an order is under way. */
        const val ACTIVE = 20L
    }
}