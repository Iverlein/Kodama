package io.github.iverlein.kodama.connector.glovo

import io.github.iverlein.kodama.connector.glovo.GlovoRules.Action
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class GlovoRulesTest {
    @Test
    fun summaryStatesThatMeanAnOrderIsUnderWay() {
        assertTrue(GlovoRules.summaryActive("DELIVERING"))
        assertTrue(GlovoRules.summaryActive("PRE_DELIVERY"))
        assertTrue(GlovoRules.summaryActive("CUSTOMER_PICKING_UP"))
        assertFalse(GlovoRules.summaryActive("DELIVERED"))
        assertFalse(GlovoRules.summaryActive("CANCELED"))
        assertFalse(GlovoRules.summaryActive(null))
    }

    @Test
    fun pollsAtTheTrackingServicesPaceWithinBounds() {
        assertEquals(120, GlovoRules.pollSeconds(tracking = false, serverSeconds = 5))
        assertEquals(20, GlovoRules.pollSeconds(tracking = true, serverSeconds = null))
        assertEquals(15, GlovoRules.pollSeconds(tracking = true, serverSeconds = 15))
        assertEquals(10, GlovoRules.pollSeconds(tracking = true, serverSeconds = 2))
        assertEquals(60, GlovoRules.pollSeconds(tracking = true, serverSeconds = 600))
    }

    @Test
    fun progressIsTheWeightedShareOfTheSegments() {
        assertNull(GlovoRules.progress(emptyList()))
        assertEquals(50 to 100, GlovoRules.progress(listOf(1.0 to 1.0, 0.0 to 1.0)))
        assertEquals(75 to 100, GlovoRules.progress(listOf(1.0 to 2.0, 0.5 to 2.0, 0.0 to 0.0, 0.25 to 0.0)))
        assertNull(GlovoRules.progress(listOf(0.5 to 0.0)))
    }

    @Test
    fun newOrderAndEveryChangeRing() {
        val (a1, s1) = GlovoRules.diff(emptyMap(), listOf("o1" to GlovoRules.CONFIRMED), null)
        assertEquals(listOf(Action.Show("o1", alert = true)), a1)
        val (a2, s2) = GlovoRules.diff(s1, listOf("o1" to GlovoRules.CONFIRMED), null)
        assertEquals(listOf(Action.Show("o1", alert = false)), a2)
        val (a3, _) = GlovoRules.diff(s2, listOf("o1" to GlovoRules.ON_THE_WAY), null)
        assertEquals(listOf(Action.Show("o1", alert = true)), a3)
    }

    @Test
    fun deliveredRingsOnceAndPastOrdersStaySilent() {
        val (a1, s1) = GlovoRules.diff(mapOf("o1" to GlovoRules.ARRIVING_SOON), listOf("o1" to GlovoRules.DELIVERED), null)
        assertEquals(listOf(Action.Show("o1", alert = true)), a1)
        val (a2, s2) = GlovoRules.diff(s1, listOf("o1" to GlovoRules.DELIVERED), null)
        assertTrue(a2.isEmpty())
        val (a3, s3) = GlovoRules.diff(s2, emptyList(), null)
        assertTrue(a3.isEmpty())
        assertTrue(s3.isEmpty())
        val (a4, _) = GlovoRules.diff(emptyMap(), listOf("old" to GlovoRules.DELIVERED), null)
        assertTrue(a4.isEmpty())
    }

    @Test
    fun vanishedOrderRingsAsCancelledOnlyWhenGlovoSaysSo() {
        val before = mapOf("o1" to GlovoRules.PREPARING, "o2" to GlovoRules.ON_THE_WAY)
        val (a, s) = GlovoRules.diff(before, emptyList(), lastCancelledId = "o1")
        assertEquals(listOf(Action.Show("o1", alert = true), Action.Drop("o2")), a)
        assertEquals(mapOf("o1" to GlovoRules.CANCELLED), s)
        val (a2, s2) = GlovoRules.diff(s, emptyList(), lastCancelledId = "o1")
        assertTrue(a2.isEmpty())
        assertTrue(s2.isEmpty())
    }

    @Test
    fun codeWaysFollowTheServersOrder() {
        fun sent(method: String, next: String, vararg methods: String) = GlovoApi.CodeSent(4, "12", method, next, methods.toList(), 30)
        // The voice call is offered only once Glovo names it as the next step.
        assertEquals(listOf("SMS", "WHATSAPP"), GlovoRules.codeWays(sent("SMS", "SMS", "SMS", "WHATSAPP")))
        assertEquals(listOf("TTS", "WHATSAPP"), GlovoRules.codeWays(sent("SMS", "TTS", "WHATSAPP", "SMS")))
        assertEquals(listOf("TTS"), GlovoRules.codeWays(sent("SMS", "TTS", "SMS")))
        assertEquals(emptyList<String>(), GlovoRules.codeWays(sent("", "")))
    }
}
