package io.github.iverlein.kodama.connector.glovo

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/** Invented answers in the shapes the app's DTOs describe. */
class GlovoApiTest {
    @Test
    fun loginGivesASessionOrASecondFactor() {
        val done = GlovoApi.parseLogin(
            """{"access":{"accessToken":"a1","refreshToken":"r1","tokenType":"bearer","expiresIn":600},"twoFactor":null}""",
            now = 1_000,
        )
        assertEquals(GlovoApi.Login.Done(GlovoApi.Session("a1", "r1", 601_000)), done)
        val second = GlovoApi.parseLogin("""{"access":null,"twoFactor":{"twoFactorToken":"t1","expiresIn":599}}""")
        assertEquals(GlovoApi.Login.SecondFactor("t1"), second)
    }

    @Test
    fun sessionSurvivesStorage() {
        val s = GlovoApi.Session("a", "r", 42)
        assertEquals(s, GlovoApi.Session.fromJson(s.toJson()))
    }

    @Test
    fun codeSentNamesTheWayAndTheNumbersEnd() {
        val c = GlovoApi.parseCodeSent(
            """{"codeLength":4,"phoneNumber":"******12","remainingTimeUntilNextStep":30,"nextStep":"TTS","primaryVerificationMethod":"SMS","availableVerificationMethods":["SMS","WHATSAPP"]}""",
        )
        assertEquals(GlovoApi.CodeSent(4, "12", "SMS", "TTS", listOf("SMS", "WHATSAPP"), 30), c)
        // Nothing left to offer: no next step, no method.
        val end = GlovoApi.parseCodeSent("""{"remainingTimeUntilNextStep":null,"nextStep":null,"availableVerificationMethods":[]}""")
        assertEquals(GlovoApi.CodeSent(4, "", "", "", emptyList(), 0), end)
    }

    @Test
    fun ordersStatusAndOrderLists() {
        assertEquals("DELIVERING" to "123", GlovoApi.parseOrdersStatus("""{"orderStatus":"DELIVERING","lastCanceledOrderId":123}"""))
        assertEquals(null to null, GlovoApi.parseOrdersStatus("""{"orderStatus":null}"""))
        assertEquals(
            listOf("1001", "1000"),
            GlovoApi.parseOrderIds("""{"orders":[{"orderId":1001,"content":{"title":"x"}},{"orderId":1000},{"orderUrn":"u"}],"pagination":{}}"""),
        )
        assertEquals(
            listOf(GlovoApi.Order("1001", "ME", "GV_ME")),
            GlovoApi.parseOrders("""{"orders":[{"orderId":"1001","countryCode":"ME","globalEntityId":"GV_ME"},{"orderId":"9"}]}"""),
        )
    }

    @Test
    fun trackingReadsStateWordingBarAndPace() {
        val t = GlovoApi.parseTracking(
            """{"data":{
                "order":{"status":"ON_THE_WAY","vertical":"food"},
                "components":{"map":{},"orderStatus":{"enabled":true,"etaTitle":"12:40 – 12:50","etaAccessibilityText":"",
                  "progressBar":{"type":"LINEAR","segments":[{"progress":1.0,"widthWeight":1,"isOngoing":false},{"progress":0.5,"widthWeight":1,"isOngoing":true}]},
                  "content":{"statusText":"The courier is on the way","subStatusText":"Ivan, scooter"}}},
                "configuration":{"pollingIntervalInSeconds":15,"staleDataThresholdInSeconds":60,"pollingEnabled":true},
                "updateTimestampMs":1}, "metadata":{}}""",
        )
        assertEquals("ON_THE_WAY", t.status)
        assertEquals("The courier is on the way", t.statusText)
        assertEquals("Ivan, scooter", t.subStatusText)
        assertEquals("12:40 – 12:50", t.etaTitle)
        assertEquals(listOf(1.0 to 1.0, 0.5 to 1.0), t.segments)
        assertEquals(15, t.pollSeconds)
        assertEquals(75 to 100, GlovoRules.progress(t.segments))
    }

    @Test
    fun trackingWithPollingOffNamesNoPace() {
        val t = GlovoApi.parseTracking("""{"data":{"order":{"status":"DELIVERED"},"configuration":{"pollingIntervalInSeconds":15,"pollingEnabled":false}}}""")
        assertEquals("DELIVERED", t.status)
        assertNull(t.pollSeconds)
        assertEquals(emptyList<Pair<Double, Double>>(), t.segments)
    }
}
