package io.github.iverlein.kodama.connector.glovo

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
 * Asks Glovo every two minutes whether an order is under way; while one is,
 * follows it through the tracking service at the pace that service names.
 * Each order has one notification, updated in place and ringing when its
 * state changes.
 */
class GlovoConnection(
    private val context: Context,
    private val account: Account,
    private val sink: Sink,
) : Connection {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val kicks = Channel<Unit>(Channel.CONFLATED)
    private var extras = JSONObject(account.extras.toString())
    private val last = mutableMapOf<String, GlovoApi.Tracking>()
    private val api = GlovoApi(
        language = extras.optString(GlovoConnector.LANGUAGE).ifEmpty { GlovoConnector.language() },
        deviceUrn = extras.optString(GlovoConnector.DEVICE_URN).ifEmpty { null },
        session = runCatching { GlovoApi.Session.fromJson(account.secret) }.getOrNull(),
        onChange = ::keep,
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

    /** A refreshed session or a new device is stored at once: Glovo may not take the old one again. */
    private fun keep(a: GlovoApi) {
        a.session?.let { sink.saveSecret(it.toJson()) }
        if (a.deviceUrn != extras.optString(GlovoConnector.DEVICE_URN)) {
            extras.put(GlovoConnector.DEVICE_URN, a.deviceUrn)
            sink.saveExtras(extras)
        }
    }

    private suspend fun loop() {
        var failures = 0
        while (scope.isActive) {
            val wait = try {
                val seconds = look()
                sink.state(LinkState.CONNECTED)
                failures = 0
                seconds
            } catch (_: GlovoApi.Unauthorized) {
                sink.state(LinkState.SIGNED_OUT)
                return
            } catch (_: GlovoApi.Blocked) {
                failures++
                sink.state(LinkState.WAITING, context.getString(R.string.glovo_blocked_poll))
                minOf(600L, 60L shl minOf(failures, 3))
            } catch (e: Exception) {
                failures++
                sink.state(LinkState.WAITING, e.message)
                minOf(300L, 15L shl minOf(failures, 5))
            }
            withTimeoutOrNull(wait * 1000) { kicks.receive() }
        }
    }

    /** One look at the orders; returns the seconds to the next. */
    private fun look(): Long {
        val seenJson = extras.optJSONObject(GlovoConnector.SEEN) ?: JSONObject()
        val before = seenJson.keys().asSequence().associateWith { seenJson.optString(it) }
        val (summary, lastCancelled) = api.ordersStatus()
        val unfinished = before.filterValues { !GlovoRules.finished(it) }.keys
        val follow = GlovoRules.summaryActive(summary) || unfinished.isNotEmpty()
        val now = mutableListOf<Pair<String, String>>()
        var serverSeconds: Int? = null
        if (follow) {
            val recent = (api.recentOrderIds(RECENT) + unfinished).distinct()
            // Orders already seen finished keep their state without being asked again.
            val (known, ask) = recent.partition { before[it]?.let(GlovoRules::finished) == true }
            known.forEach { now += it to before.getValue(it) }
            for (o in api.trackingIds(ask)) {
                val t = try {
                    api.tracking(o)
                } catch (_: GlovoApi.HttpError) {
                    continue // no live tracking for this one
                }
                if (t.status.isEmpty()) continue
                last[o.orderId] = t
                now += o.orderId to t.status
                if (!GlovoRules.finished(t.status)) {
                    serverSeconds = listOfNotNull(serverSeconds, t.pollSeconds).minOrNull()
                }
            }
        }
        show(before, now, lastCancelled)
        val underWay = now.any { !GlovoRules.finished(it.second) }
        return GlovoRules.pollSeconds(underWay, serverSeconds)
    }

    private fun show(before: Map<String, String>, now: List<Pair<String, String>>, lastCancelled: String?) {
        val (actions, seen) = GlovoRules.diff(before, now, lastCancelled)
        for (a in actions) when (a) {
            is GlovoRules.Action.Drop -> {
                sink.untrack(a.id)
                last.remove(a.id)
            }
            is GlovoRules.Action.Show -> sink.track(tracked(a.id, seen[a.id] ?: continue, a.alert))
        }
        if (seen != before) {
            extras.put(GlovoConnector.SEEN, JSONObject(seen as Map<*, *>))
            sink.saveExtras(extras)
        }
    }

    private fun tracked(id: String, state: String, alert: Boolean): Tracked {
        val t = last[id]?.takeIf { it.status == state }
        val done = GlovoRules.finished(state)
        val title = t?.statusText?.ifEmpty { null } ?: stateText(state)
        val text = if (t == null) {
            ""
        } else {
            listOf(t.etaTitle, t.subStatusText).filter { it.isNotBlank() }.joinToString("\n")
        }
        return Tracked(
            key = id,
            title = title,
            text = text,
            progress = if (done || t == null) null else GlovoRules.progress(t.segments),
            ongoing = !done,
            alert = alert,
            timeMillis = System.currentTimeMillis(),
        )
    }

    private fun stateText(state: String): String = context.getString(
        when (state) {
            GlovoRules.CONFIRMED, GlovoRules.PENDING_ACCEPTANCE -> R.string.glovo_confirmed
            GlovoRules.STARTING, GlovoRules.PREPARING -> R.string.glovo_preparing
            GlovoRules.FINISHING -> R.string.glovo_finishing
            GlovoRules.READY -> R.string.glovo_ready
            GlovoRules.ON_THE_WAY -> R.string.glovo_on_the_way
            GlovoRules.ARRIVING_SOON -> R.string.glovo_arriving
            GlovoRules.DELIVERED -> R.string.glovo_delivered
            GlovoRules.CANCELLED -> R.string.glovo_cancelled
            else -> R.string.glovo_order
        },
    )

    private companion object {
        /** How many of the newest orders are looked at for active ones. */
        const val RECENT = 5
    }
}
