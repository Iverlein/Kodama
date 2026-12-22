package io.github.iverlein.kodama.connector.greentaxi

/**
 * What Green Taxi's order states mean and when one rings. The live state of
 * an order is `data.orders[].state` of get_order_state, the Bitmaster Taxophone
 * API as the app 18.1.0 reads it; the states are the flat enum the app's
 * CreatedOrder names. There is no tracking bar and no progress to draw.
 */
object GreenTaxiRules {
    const val NEW = "new"
    const val WAITING_CONFIRM = "waiting_confirm"
    const val WAITING_HOLD = "waiting_hold"
    const val IN_QUEUE = "in_queue"
    const val PAY_TYPE_DEFINED = "pay_type_defined"
    const val CALC_COMPLETED = "calc_completed"
    const val CREW_ASSIGNED = "crew_assigned"
    const val CREW_AT_PLACE = "crew_at_place"
    const val MOVING_TO_SOURCE = "moving_to_source_address"
    const val CLIENT_INSIDE = "client_inside"
    const val DRIVER_REFUSED = "driver_refused"
    const val ABORTED = "aborted"
    const val FINISHED = "finished"

    /** The states an order rests in until something moves it on; the ride is under way. */
    private val UNDER_WAY = setOf(NEW, WAITING_CONFIRM, WAITING_HOLD, IN_QUEUE, PAY_TYPE_DEFINED, CALC_COMPLETED)

    /** The states that end the order: it rings once and is then forgotten. */
    private val TERMINAL = setOf(FINISHED, ABORTED, DRIVER_REFUSED)

    fun underWay(state: String): Boolean = state in UNDER_WAY

    fun finished(state: String) = state in TERMINAL

    /**
     * Compares the states last seen ([before], by order id) with the orders
     * now. A new order or a changed state rings; a finished order rings once
     * and is then forgotten. The server names no cancelled order, so an order
     * that leaves the list simply loses its notification.
     */
    fun diff(
        before: Map<String, String>,
        now: List<Pair<String, String>>,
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
            if (!finished(old)) actions += Action.Drop(id)
        }
        return actions to seen
    }

    sealed interface Action {
        /** Show or update the order's notification; [alert] rings. */
        data class Show(val id: String, val alert: Boolean) : Action

        /** The order has left the active list: its notification goes, silently. */
        data class Drop(val id: String) : Action
    }
}