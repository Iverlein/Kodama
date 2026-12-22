package io.github.iverlein.kodama.connector.greentaxi

import io.github.iverlein.kodama.connector.greentaxi.GreenTaxiRules.Action
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class GreenTaxiRulesTest {
    @Test
    fun onlyTheRestingStatesMeanTheRideIsUnderWay() {
        assertTrue(GreenTaxiRules.underWay(GreenTaxiRules.NEW))
        assertTrue(GreenTaxiRules.underWay(GreenTaxiRules.IN_QUEUE))
        assertTrue(GreenTaxiRules.underWay(GreenTaxiRules.CALC_COMPLETED))
        assertFalse(GreenTaxiRules.underWay(GreenTaxiRules.CLIENT_INSIDE))
        assertFalse(GreenTaxiRules.underWay(GreenTaxiRules.FINISHED))
    }

    @Test
    fun finishedRingsOnceAndPastOrdersStaySilent() {
        val (a1, s1) = GreenTaxiRules.diff(mapOf("o1" to GreenTaxiRules.CREW_ASSIGNED), listOf("o1" to GreenTaxiRules.FINISHED))
        assertEquals(listOf(Action.Show("o1", alert = true)), a1)
        val (a2, s2) = GreenTaxiRules.diff(s1, listOf("o1" to GreenTaxiRules.FINISHED))
        assertTrue(a2.isEmpty())
        val (a3, s3) = GreenTaxiRules.diff(s2, emptyList())
        assertTrue(a3.isEmpty())
        assertTrue(s3.isEmpty())
        val (a4, _) = GreenTaxiRules.diff(emptyMap(), listOf("old" to GreenTaxiRules.FINISHED))
        assertTrue(a4.isEmpty())
    }

    @Test
    fun newOrderAndEveryChangeRing() {
        val (a1, s1) = GreenTaxiRules.diff(emptyMap(), listOf("o1" to GreenTaxiRules.NEW))
        assertEquals(listOf(Action.Show("o1", alert = true)), a1)
        val (a2, s2) = GreenTaxiRules.diff(s1, listOf("o1" to GreenTaxiRules.NEW))
        assertEquals(listOf(Action.Show("o1", alert = false)), a2)
        val (a3, _) = GreenTaxiRules.diff(s2, listOf("o1" to GreenTaxiRules.CLIENT_INSIDE))
        assertEquals(listOf(Action.Show("o1", alert = true)), a3)
    }

    @Test
    fun vanishedOrderLosesItsNotificationSilently() {
        val before = mapOf("o1" to GreenTaxiRules.IN_QUEUE, "o2" to GreenTaxiRules.CLIENT_INSIDE)
        val (a, s) = GreenTaxiRules.diff(before, emptyList())
        assertEquals(listOf(Action.Drop("o1"), Action.Drop("o2")), a)
        assertTrue(s.isEmpty())
        val (a2, s2) = GreenTaxiRules.diff(s, emptyList())
        assertTrue(a2.isEmpty())
        assertTrue(s2.isEmpty())
    }
}