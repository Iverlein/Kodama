package io.github.iverlein.kodama.connector.glovo

/**
 * What Glovo's order states mean and when one rings. The live state of an
 * order is `data.order.status` of Delivery Hero's tracking service, as the
 * app 2026.51.0 reads it; whether anything is under way at all is
 * `orderStatus` of /v1/customers/orders/status.
 */
object GlovoRules {
    const val CONFIRMED = "CONFIRMED"
    const val PENDING_ACCEPTANCE = "PENDING_ACCEPTANCE"
    const val STARTING = "STARTING"
    const val PREPARING = "PREPARING"
    const val FINISHING = "FINISHING"
    const val READY = "READY"
    const val ON_THE_WAY = "ON_THE_WAY"
    const val ARRIVING_SOON = "ARRIVING_SOON"
    const val DELIVERED = "DELIVERED"

    /** Not a tracking state: the order left the list of active ones as cancelled. */
    const val CANCELLED = "CANCELLED"

    /** The orders tab's summary states that mean an order is under way. */
    private val ACTIVE_SUMMARY = setOf("ARRIVING", "DELIVERING", "DELIVERING_PREVIOUS_BUNDLED_ORDERS", "CUSTOMER_PICKING_UP", "PRE_DELIVERY")

    fun summaryActive(orderStatus: String?): Boolean = orderStatus in ACTIVE_SUMMARY

    fun finished(state: String) = state == DELIVERED || state == CANCELLED

    /** Seconds to the next look. While an order is tracked the tracking service names the pace; it is kept between 10 s and a minute. */
    fun pollSeconds(tracking: Boolean, serverSeconds: Int?): Long = when {
        !tracking -> 120
        serverSeconds == null || serverSeconds <= 0 -> 20
        else -> serverSeconds.toLong().coerceIn(10, 60)
    }

    /** Steps done and steps in all from the tracking bar's segments (each `progress` 0..1, `widthWeight`); null without segments. */
    fun progress(segments: List<Pair<Double, Double>>): Pair<Int, Int>? {
        if (segments.isEmpty()) return null
        val total = segments.sumOf { it.second.coerceAtLeast(0.0) }
        if (total <= 0.0) return null
        val done = segments.sumOf { it.first.coerceIn(0.0, 1.0) * it.second.coerceAtLeast(0.0) }
        return Math.round(done / total * 100).toInt() to 100
    }

    /**
     * The ways to ask for the code again, as the app offers them: the step
     * Glovo names next, then the first available way other than the one just
     * used. Empty when Glovo names no next step: only a new sign-in sends more.
     */
    fun codeWays(sent: GlovoApi.CodeSent): List<String> {
        if (sent.next.isEmpty()) return emptyList()
        return listOfNotNull(sent.next, sent.methods.firstOrNull { it != sent.method }).distinct()
    }

    sealed interface Action {
        /** Show or update the order's notification; [alert] rings. */
        data class Show(val id: String, val alert: Boolean) : Action

        /** The order has left the active list: its notification goes, silently. */
        data class Drop(val id: String) : Action
    }

    /**
     * Compares the states last seen ([before], by order id) with the active
     * orders now. A new order or a changed state rings; a finished order rings
     * once and is then forgotten. An order gone from the list rings as
     * cancelled when Glovo names it as the last cancelled one, and otherwise
     * loses its notification.
     */
    fun diff(
        before: Map<String, String>,
        now: List<Pair<String, String>>,
        lastCancelledId: String?,
    ): Pair<List<Action>, Map<String, String>> {
        val actions = mutableListOf<Action>()
        val seen = mutableMapOf<String, String>()
        for ((id, state) in now) {
            val old = before[id]
            if (finished(state)) {
                if (old != null && !finished(old)) actions += Action.Show(id, alert = true)
                seen[id] = state
                continue
            }
            actions += Action.Show(id, alert = old != state)
            seen[id] = state
        }
        before.filterKeys { id -> now.none { it.first == id } }.forEach { (id, old) ->
            when {
                finished(old) -> {}
                id == lastCancelledId -> {
                    actions += Action.Show(id, alert = true)
                    seen[id] = CANCELLED
                }
                else -> actions += Action.Drop(id)
            }
        }
        return actions to seen
    }
}
