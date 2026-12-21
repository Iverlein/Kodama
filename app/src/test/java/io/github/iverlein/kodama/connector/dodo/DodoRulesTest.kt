package io.github.iverlein.kodama.connector.dodo

import io.github.iverlein.kodama.connector.dodo.DodoRules.Action
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class DodoRulesTest {
    @Test
    fun pollsFastOnlyWhileAnOrderIsUnderWay() {
        assertEquals(120, DodoRules.pollSeconds(emptyList()))
        assertEquals(120, DodoRules.pollSeconds(listOf(DodoRules.COMPLETED)))
        assertEquals(60, DodoRules.pollSeconds(listOf(DodoRules.DEFERRED_DELIVERY)))
        assertEquals(15, DodoRules.pollSeconds(listOf(DodoRules.DEFERRED_DELIVERY, DodoRules.ON_THE_WAY)))
    }

    @Test
    fun newOrderAndEveryChangeRing() {
        val (a1, s1) = DodoRules.diff(emptyMap(), listOf("o1" to DodoRules.ACCEPTED))
        assertEquals(listOf(Action.Show("o1", alert = true)), a1)
        val (a2, s2) = DodoRules.diff(s1, listOf("o1" to DodoRules.ACCEPTED))
        assertEquals(listOf(Action.Show("o1", alert = false)), a2)
        val (a3, _) = DodoRules.diff(s2, listOf("o1" to DodoRules.COOKING))
        assertEquals(listOf(Action.Show("o1", alert = true)), a3)
    }

    @Test
    fun finishedRingsOnceAndOldFinishedOrdersStaySilent() {
        val (a1, s1) = DodoRules.diff(mapOf("o1" to DodoRules.ON_THE_WAY), listOf("o1" to DodoRules.COMPLETED))
        assertEquals(listOf(Action.Show("o1", alert = true)), a1)
        val (a2, _) = DodoRules.diff(s1, listOf("o1" to DodoRules.COMPLETED))
        assertTrue(a2.isEmpty())
        val (a3, _) = DodoRules.diff(emptyMap(), listOf("old" to DodoRules.CANCELLED))
        assertTrue(a3.isEmpty())
    }

    @Test
    fun vanishedOrderLosesItsNotification() {
        val (a, s) = DodoRules.diff(mapOf("o1" to DodoRules.ON_THE_WAY, "o2" to DodoRules.COMPLETED), emptyList())
        assertEquals(listOf(Action.Drop("o1")), a)
        assertTrue(s.isEmpty())
    }

    @Test
    fun phoneNumbersGetTheCountryCode() {
        assertEquals("+38267123456", DodoApi.normalisePhone("+382 67 123 456", "+382"))
        assertEquals("+38267123456", DodoApi.normalisePhone("067 123 456", "+382"))
        assertEquals("+79161234567", DodoApi.normalisePhone("+7 916 123-45-67", "+382"))
        assertEquals("+38267123456", DodoApi.normalisePhone("0038267123456", "+382"))
    }

    @Test
    fun captchaBodyNamesProviderAndKey() {
        val y = DodoApi.captchaFrom("""{"verificationKey":"k1","verificationProvider":2,"mode":2}""", "en-US")
        assertEquals("k1", y.verificationKey)
        assertEquals(io.github.iverlein.kodama.core.Captcha.Provider.YANDEX, y.captcha.provider)
        val h = DodoApi.captchaFrom("""{"verificationKey":"k2","verificationProvider":1,"mode":0}""", "en-US")
        assertEquals(io.github.iverlein.kodama.core.Captcha.Provider.HCAPTCHA, h.captcha.provider)
    }
}
