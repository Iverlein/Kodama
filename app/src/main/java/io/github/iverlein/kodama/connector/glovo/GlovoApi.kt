package io.github.iverlein.kodama.connector.glovo

import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.TimeZone
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * Glovo's customer API (api.glovoapp.com) and Delivery Hero's order tracking
 * (<country>.usehurrier.com), as the Android app 2026.51.0 calls them.
 * docs/glovo-protocol.md describes both. Blocking: call off the main thread.
 */
class GlovoApi(
    private val language: String,
    /** The device Glovo knows this client as; registered again if Glovo has forgotten it. */
    var deviceUrn: String?,
    var session: Session?,
    /** Called with every new session (a refresh) and every new device, to be stored. */
    private val onChange: (GlovoApi) -> Unit = {},
) {
    data class Session(val accessToken: String, val refreshToken: String, val expiresAtMillis: Long) {
        fun toJson(): String = JSONObject()
            .put("access", accessToken).put("refresh", refreshToken).put("expires", expiresAtMillis).toString()

        companion object {
            fun fromJson(text: String): Session {
                val o = JSONObject(text)
                return Session(o.getString("access"), o.getString("refresh"), o.optLong("expires"))
            }
        }
    }

    /** What the password grant answers: a session, or a second factor to pass first. */
    sealed interface Login {
        data class Done(val session: Session) : Login
        data class SecondFactor(val token: String) : Login
    }

    /**
     * How the second factor's code was sent, and what Glovo offers after it:
     * [next] (SMS, WHATSAPP, TTS for a voice call; empty when nothing is left)
     * in [waitSeconds]. next_step's answer has neither length nor number.
     */
    data class CodeSent(
        val codeLength: Int,
        val phoneTail: String,
        val method: String,
        val next: String,
        val methods: List<String>,
        val waitSeconds: Int,
    )

    data class Order(val orderId: String, val countryCode: String, val globalEntityId: String)

    data class Tracking(
        val status: String,
        val statusText: String,
        val subStatusText: String,
        val etaTitle: String,
        /** (progress 0..1, width weight) of each segment of the tracking bar. */
        val segments: List<Pair<Double, Double>>,
        val pollSeconds: Int?,
    )

    class Unauthorized : IOException("signed out")

    /** CloudFront, in front of Glovo, refused the request before Glovo saw it: it does so for sign-in from VPN and hosting addresses. */
    class Blocked : IOException("blocked by Glovo's firewall")

    class HttpError(val code: Int, val body: String) : IOException("HTTP $code") {
        /** Glovo's own message, from {"error": {"message"}} or {"message"}. */
        val glovoMessage: String
            get() = runCatching {
                val o = JSONObject(body)
                o.optJSONObject("error")?.let { str(it, "message") }?.ifEmpty { null } ?: str(o, "message")
            }.getOrDefault("").ifEmpty { body.take(200) }

        val errorCode: String get() = runCatching { str(JSONObject(body), "errorCode") }.getOrDefault("")
    }

    // Sign-in

    fun registerDevice(): String {
        val body = JSONObject()
            .put("osVersion", android.os.Build.VERSION.RELEASE ?: "")
            .put("appVersion", APP_VERSION)
            .put("androidId", UUID.randomUUID().toString().replace("-", "").take(16))
            .put("model", android.os.Build.MODEL ?: "")
            .put("manufacturerId", android.os.Build.MANUFACTURER ?: "")
            .put(
                "extraDeviceInfo",
                JSONObject().put("screenWidth", 1080).put("screenHeight", 2400)
                    .put("timezoneOffset", -TimeZone.getDefault().getOffset(System.currentTimeMillis()) / 60000),
            )
            // Glovo refuses a device without a fingerprint; the web client sends a random client id as one.
            .put("fingerprints", JSONArray().put(JSONObject().put("provider", "CWUID").put("fingerprint", UUID.randomUUID().toString())))
        val urn = JSONObject(send(post("/identity/v4/devices", body), auth = false, device = false)).getString("urn")
        deviceUrn = urn
        onChange(this)
        return urn
    }

    fun login(email: String, password: String): Login {
        val body = JSONObject().put("grantType", "password").put("username", email).put("password", password)
        return parseLogin(send(post("/oauth/token", body), auth = false))
    }

    /** Sends the first code, by SMS. Once per token: asking for `start` again uses up Glovo's ways without sending. */
    fun startCode(twoFactorToken: String): CodeSent = askCode("start", twoFactorToken, "SMS")

    /** Sends the code again by [method], one of the ways the last answer offered, once its wait is over. */
    fun nextCode(twoFactorToken: String, method: String): CodeSent = askCode("next_step", twoFactorToken, method)

    private fun askCode(step: String, twoFactorToken: String, method: String): CodeSent {
        val body = JSONObject().put("twoFactorToken", twoFactorToken).put("selectedVerificationMethod", method)
        return parseCodeSent(send(post("/oauth/2fa/phone_verification/$step", body), auth = false))
    }

    fun checkCode(twoFactorToken: String, code: String): Session {
        val body = JSONObject().put("twoFactorToken", twoFactorToken).put("code", code)
        val s = parseSession(JSONObject(send(post("/oauth/2fa/phone_verification/validate", body), auth = false)))
        session = s
        return s
    }

    // Orders

    /** The orders tab's summary: whether anything is under way, and the order cancelled last. */
    fun ordersStatus(): Pair<String?, String?> = parseOrdersStatus(get("/v1/customers/orders/status?includeScheduled=true"))

    /** The newest orders' ids, newest first; active ones are among them. */
    fun recentOrderIds(limit: Int): List<String> = parseOrderIds(get("/v3/customer/orders-list?limit=$limit&offset=0"))

    /** Where each order is tracked; orders without live tracking are left out by Glovo. */
    fun trackingIds(ids: List<String>): List<Order> =
        if (ids.isEmpty()) emptyList() else parseOrders(get("/v1/customer/orders/tracking/init?orderIds=" + ids.joinToString(",")))

    fun tracking(o: Order): Tracking {
        val url = "https://${o.countryCode.lowercase()}.usehurrier.com/api/tui/v1/tracking/orders/${o.orderId}"
        val b = Request.Builder().url(url.toHttpUrl()).get()
            .header("Global-Entity-Id", o.globalEntityId)
            .header("Accept-Language", language)
            .header("TUI-App-Platform", "Android")
            .header("TUI-App-Version", APP_VERSION)
            .header("TUI-Sdk-Version", TUI_SDK_VERSION)
            .header("TUI-Request-Id", UUID.randomUUID().toString())
            .header("TUI-Timezone", TimeZone.getDefault().id)
        return parseTracking(send(b, glovoHeaders = false))
    }

    // Transport

    private fun get(path: String): String = send(Request.Builder().url(API + path).get())

    private fun post(path: String, json: JSONObject): Request.Builder =
        Request.Builder().url(API + path).post(json.toString().toRequestBody(JSON))

    /**
     * Sends with the app's headers. A session about to run out is refreshed
     * first; a 401 refreshes once and repeats; a forgotten device is
     * registered again, as the app does.
     */
    private fun send(b: Request.Builder, auth: Boolean = true, device: Boolean = true, glovoHeaders: Boolean = true): String {
        if (auth) freshen(force = false)
        var refreshed = false
        var reregistered = false
        while (true) {
            if (glovoHeaders) appHeaders(b, device)
            if (auth) b.header("Authorization", session?.accessToken ?: throw Unauthorized())
            client.newCall(b.build()).execute().use { r ->
                val text = r.body?.string().orEmpty()
                if (r.isSuccessful) return text
                val error = HttpError(r.code, text)
                when {
                    r.code == 403 && r.header("Content-Type").orEmpty().contains("html") && text.contains("Request blocked") -> throw Blocked()
                    r.code == 401 && error.errorCode == "device_urn_not_found" && device && !reregistered -> {
                        reregistered = true
                        registerDevice()
                    }
                    r.code == 401 && auth && !refreshed -> {
                        refreshed = true
                        freshen(force = true)
                    }
                    r.code == 401 && auth -> throw Unauthorized()
                    else -> throw error
                }
            }
        }
    }

    private fun freshen(force: Boolean) {
        val s = session ?: throw Unauthorized()
        if (!force && System.currentTimeMillis() < s.expiresAtMillis - 60_000) return
        val b = post("/oauth/refresh", JSONObject().put("refreshToken", s.refreshToken))
        appHeaders(b, device = true)
        client.newCall(b.build()).execute().use { r ->
            val text = r.body?.string().orEmpty()
            when {
                r.isSuccessful -> {
                    session = parseSession(JSONObject(text))
                    onChange(this)
                }
                r.code == 400 || r.code == 401 -> throw Unauthorized()
                else -> throw HttpError(r.code, text)
            }
        }
    }

    private fun appHeaders(b: Request.Builder, device: Boolean) {
        b.header("Accept", "application/json")
            .header("Accept-Language", language)
            .header("Glovo-App-Platform", "Android")
            .header("Glovo-App-Type", "customer")
            .header("Glovo-App-Version", APP_VERSION)
            .header("Glovo-App-Build", APP_BUILD)
            .header("Glovo-App-Development-State", "Production")
            .header("Glovo-Client-Info", "android-customer/$APP_VERSION-$APP_BUILD-Production")
            .header("Glovo-API-Version", API_VERSION)
            .header("Glovo-Language-Code", language)
            .header("Glovo-Device-OSVersion", android.os.Build.VERSION.RELEASE ?: "")
            .header("Glovo-Request-Id", UUID.randomUUID().toString())
            .header("Glovo-Request-TTL", "20000")
        b.removeHeader("Glovo-Device-URN")
        if (device) deviceUrn?.let { b.header("Glovo-Device-URN", it) }
    }

    companion object {
        const val API = "https://api.glovoapp.com"
        const val APP_VERSION = "2026.51.0"
        const val APP_BUILD = "432130"
        const val API_VERSION = "14"
        const val TUI_SDK_VERSION = "3.6.0"
        private val JSON = "application/json; charset=utf-8".toMediaType()

        val client: OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .build()

        /** The text of a JSON field; JSON null and absence both give "". */
        fun str(o: JSONObject, key: String): String = if (o.isNull(key)) "" else o.optString(key)

        fun parseSession(o: JSONObject, now: Long = System.currentTimeMillis()): Session = Session(
            accessToken = str(o, "accessToken").ifEmpty { throw IOException("no access token in the answer") },
            refreshToken = str(o, "refreshToken").ifEmpty { throw IOException("no refresh token in the answer") },
            expiresAtMillis = now + o.optLong("expiresIn") * 1000,
        )

        /** {"access": {accessToken, refreshToken, expiresIn}} or {"twoFactor": {twoFactorToken}}. */
        fun parseLogin(text: String, now: Long = System.currentTimeMillis()): Login {
            val o = JSONObject(text)
            o.optJSONObject("twoFactor")?.let { t ->
                str(t, "twoFactorToken").takeIf { it.isNotEmpty() }?.let { return Login.SecondFactor(it) }
            }
            val access = o.optJSONObject("access") ?: throw IOException("neither a session nor a second factor in the answer")
            return Login.Done(parseSession(access, now))
        }

        fun parseCodeSent(text: String): CodeSent {
            val o = JSONObject(text)
            val methods = o.optJSONArray("availableVerificationMethods") ?: JSONArray()
            return CodeSent(
                codeLength = o.optInt("codeLength", 4),
                phoneTail = str(o, "phoneNumber").takeLast(2),
                method = str(o, "primaryVerificationMethod"),
                next = str(o, "nextStep"),
                methods = (0 until methods.length()).map { methods.optString(it) },
                waitSeconds = o.optInt("remainingTimeUntilNextStep", 0),
            )
        }

        fun parseOrdersStatus(text: String): Pair<String?, String?> {
            val o = JSONObject(text)
            return str(o, "orderStatus").ifEmpty { null } to str(o, "lastCanceledOrderId").ifEmpty { null }
        }

        fun parseOrderIds(text: String): List<String> {
            val arr = JSONObject(text).optJSONArray("orders") ?: return emptyList()
            return (0 until arr.length()).mapNotNull { i -> arr.optJSONObject(i)?.let { str(it, "orderId") }?.ifEmpty { null } }
        }

        fun parseOrders(text: String): List<Order> {
            val arr = JSONObject(text).optJSONArray("orders") ?: return emptyList()
            return (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i) ?: return@mapNotNull null
                val id = str(o, "orderId")
                val cc = str(o, "countryCode")
                if (id.isEmpty() || cc.isEmpty()) null else Order(id, cc, str(o, "globalEntityId"))
            }
        }

        /** The tracking answer: data.order.status, data.components.orderStatus, data.configuration. */
        fun parseTracking(text: String): Tracking {
            val data = JSONObject(text).optJSONObject("data") ?: JSONObject()
            val order = data.optJSONObject("order") ?: JSONObject()
            val status = data.optJSONObject("components")?.optJSONObject("orderStatus") ?: JSONObject()
            val content = status.optJSONObject("content") ?: JSONObject()
            val config = data.optJSONObject("configuration") ?: JSONObject()
            return Tracking(
                status = str(order, "status"),
                statusText = str(content, "statusText"),
                subStatusText = str(content, "subStatusText"),
                etaTitle = str(status, "etaTitle"),
                segments = segments(status.opt("progressBar")),
                pollSeconds = if (config.has("pollingIntervalInSeconds") && config.optBoolean("pollingEnabled", true)) {
                    config.optInt("pollingIntervalInSeconds")
                } else {
                    null
                },
            )
        }

        /** Every {progress, widthWeight} object anywhere in the progress bar, in order. */
        private fun segments(bar: Any?): List<Pair<Double, Double>> {
            val out = mutableListOf<Pair<Double, Double>>()
            fun walk(x: Any?) {
                when (x) {
                    is JSONObject -> {
                        if (x.has("progress") && x.has("widthWeight")) {
                            out += x.optDouble("progress", 0.0) to x.optDouble("widthWeight", 0.0)
                        } else {
                            x.keys().forEach { walk(x.opt(it)) }
                        }
                    }
                    is JSONArray -> (0 until x.length()).forEach { walk(x.opt(it)) }
                }
            }
            walk(bar)
            return out
        }
    }
}
