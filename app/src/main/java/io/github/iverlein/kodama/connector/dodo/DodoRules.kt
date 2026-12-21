package io.github.iverlein.kodama.connector.dodo

/**
 * What Dodo's order states mean and when one rings. orderStateInfo.state in
 * GET api/v2/order, mapped as the app 26.24.1 maps it.
 */
object DodoRules {
    const val UNKNOWN = 0
    const val ACCEPTED = 1
    const val DEFERRED_DELIVERY = 2
    const val DEFERRED_CARRYOUT_COOKING = 3
    const val DEFERRED_CARRYOUT = 4
    const val COOKING = 5
    const val PACKING = 6
    const val READY_FOR_CARRYOUT = 7
    const val ON_THE_WAY = 8
    const val COMPLETED = 9
    const val CANCELLED = 10
    const val COURIER_LATE = 11

    /** Being made or brought now: poll fast, keep the notification on. */
    fun underWay(state: Int) = state in setOf(ACCEPTED, COOKING, PACKING, READY_FOR_CARRYOUT, ON_THE_WAY, COURIER_LATE)

    fun deferred(state: Int) = state in setOf(DEFERRED_DELIVERY, DEFERRED_CARRYOUT_COOKING, DEFERRED_CARRYOUT)

    fun finished(state: Int) = state == COMPLETED || state == CANCELLED

    /** Seconds to the next look: 15 while an order is under way, 60 for a scheduled one, else 120. */
    fun pollSeconds(states: Collection<Int>): Long = when {
        states.any(::underWay) -> 15
        states.any(::deferred) -> 60
        else -> 120
    }

    sealed interface Action {
        /** Show or update the order's notification; [alert] rings. */
        data class Show(val id: String, val alert: Boolean) : Action

        /** The order has left the list: its notification goes, silently. */
        data class Drop(val id: String) : Action
    }

    /**
     * Compares the states last seen ([before], by order id) with the list now.
     * A new order or a changed state rings; a finished order rings once and is
     * then forgotten; an order gone from the list loses its notification.
     */
    fun diff(before: Map<String, Int>, now: List<Pair<String, Int>>): Pair<List<Action>, Map<String, Int>> {
        val actions = mutableListOf<Action>()
        val seen = mutableMapOf<String, Int>()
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
        before.keys.filter { id -> now.none { it.first == id } }.forEach { id ->
            if (!finished(before.getValue(id))) actions += Action.Drop(id)
        }
        return actions to seen
    }
}
