package io.github.iverlein.kodama.connector.dodo

import io.github.iverlein.kodama.core.Captcha
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * Dodo Pizza's mobile API (mapi.dodois.*), as its Android app 26.24.1 calls it.
 * docs/dodo-protocol.md describes it. Blocking: call off the main thread.
 */
class DodoApi(
    private val baseUrl: String,
    private val countryCode: String,
    private val deviceId: String,
    private val language: String,
    private val token: String? = null,
) {
    /** The server wants a captcha solved before it answers; repeat the call with [Verification]. */
    class CaptchaNeeded(val captcha: Captcha, val verificationKey: String) : IOException("captcha")

    class Unauthorized : IOException("401")

    /** Azure Front Door, in front of Dodo, refused the request before Dodo saw it: it does so for VPN and hosting addresses. */
    class Blocked : IOException("blocked by Dodo's firewall")

    class HttpError(val code: Int, val body: String, val retryAfterSec: Long? = null) : IOException("HTTP $code")

    data class Verification(val token: String, val key: String)

    data class Country(val code: String, val name: String, val isoName: String, val baseUrl: String, val phoneCode: String, val phoneMask: String)

    data class Order(
        val id: String,
        val number: Int,
        val type: Int,
        val state: Int,
        val finishedBars: Int,
        val totalBars: Int,
        val title: String,
        val subtitle: String,
        val body: String,
    )

    fun sendPinCode(phone: String, verification: Verification?) {
        post("api/v3/login/sendPinCode", JSONObject().put("phoneNumber", phone), verification, mapOf("SessionId" to ""))
    }

    /** Returns the bearer token. */
    fun authorize(phone: String, code: String, verification: Verification?): String {
        val body = JSONObject().put("Phone", phone).put("Password", code).put("Country", countryCode).put("AppsFlyerId", "")
        val r = JSONObject(post("api/v1/login/authorize", body, verification))
        return r.optString("token").ifEmpty { throw IOException("no token in the answer") }
    }

    fun orders(verification: Verification?): List<Order> {
        val r = JSONObject(call(Request.Builder().url(url("api/v2/order")).get(), verification))
        val arr = r.optJSONArray("orders") ?: JSONArray()
        return (0 until arr.length()).mapNotNull { i -> arr.optJSONObject(i)?.let(::order) }
    }

    private fun order(o: JSONObject): Order {
        val info = o.optJSONObject("orderStateInfo") ?: JSONObject()
        val widget = o.optJSONObject("widget") ?: JSONObject()
        return Order(
            id = str(o, "orderUUId").ifEmpty { str(o, "orderUuid") },
            number = o.optInt("orderNumber"),
            type = o.optInt("orderType"),
            state = info.optInt("state"),
            finishedBars = info.optInt("finishedBars"),
            totalBars = info.optInt("totalBars"),
            title = str(widget, "title"),
            subtitle = str(widget, "subtitle"),
            body = str(widget, "body"),
        )
    }

    private fun url(path: String) = baseUrl.trimEnd('/') + "/" + path

    private fun post(path: String, json: JSONObject, verification: Verification?, extra: Map<String, String> = emptyMap()): String {
        val b = Request.Builder().url(url(path)).post(json.toString().toRequestBody(JSON))
        extra.forEach { (k, v) -> b.header(k, v) }
        return call(b, verification)
    }

    private fun call(b: Request.Builder, verification: Verification?): String {
        b.header("CountryCode", countryCode)
            .header("LocalityId", "")
            .header("LanguageCode", language)
            .header("Client", "Android")
            .header("ApiVersion", API_VERSION)
            .header("ClientVersion", CLIENT_VERSION)
            .header("DeviceId", deviceId)
            .header("WorkflowId", "")
            .header("AntifraudSessionId", "")
            .header("X-Correlation-ID", UUID.randomUUID().toString())
        token?.let { b.header("Authorization", "Bearer $it") }
        verification?.let { b.header("VerificationToken", it.token).header("VerificationKey", it.key) }
        client.newCall(b.build()).execute().use { r ->
            val text = r.body?.string().orEmpty()
            when {
                r.isSuccessful -> return text
                r.code == 401 && token != null -> throw Unauthorized()
                r.code == 418 -> throw captchaFrom(text, language)
                r.code == 403 && r.header("x-azure-ref") != null && text.contains("blocked", ignoreCase = true) -> throw Blocked()
                else -> throw HttpError(r.code, text, r.header("Retry-After")?.toLongOrNull())
            }
        }
    }

    companion object {
        const val API_VERSION = "3.79.0"
        const val CLIENT_VERSION = "26.24.1"
        val HOSTS = listOf("https://mapi.dodois.io", "https://mapi.dodois.com", "https://mapi.dodois.ru")
        private val JSON = "application/json; charset=utf-8".toMediaType()

        val client: OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .build()

        /** The countries Dodo works in, from the first host that answers. */
        fun countries(language: String): List<Country> {
            var last: Exception? = null
            for (host in HOSTS) {
                try {
                    val req = Request.Builder().url("$host/api/v1/countries?languageCode=ru-RU")
                        .header("Client", "Android").header("ApiVersion", API_VERSION)
                        .header("ClientVersion", CLIENT_VERSION).header("LanguageCode", language)
                        .build()
                    client.newCall(req).execute().use { r ->
                        if (!r.isSuccessful) throw HttpError(r.code, "")
                        return parseCountries(r.body?.string().orEmpty())
                    }
                } catch (e: Exception) {
                    last = e
                }
            }
            throw last ?: IOException("no host answered")
        }

        fun parseCountries(text: String): List<Country> {
            val arr = JSONArray(text)
            return (0 until arr.length()).mapNotNull { i ->
                val c = arr.optJSONObject(i) ?: return@mapNotNull null
                val phone = c.optJSONObject("phone") ?: JSONObject()
                val base = str(c, "baseUrl")
                if (base.isEmpty()) return@mapNotNull null
                Country(c.opt("code").toString(), str(c, "name"), str(c, "isoName"), base, str(phone, "code"), str(phone, "mask"))
            }
        }

        /** The 418 body: {"verificationKey", "verificationProvider": 1 hCaptcha | 2 Yandex, "mode"}. */
        fun captchaFrom(text: String, language: String): CaptchaNeeded {
            val o = runCatching { JSONObject(text) }.getOrDefault(JSONObject())
            val key = str(o, "verificationKey")
            val provider = if (o.optInt("verificationProvider") == 2) Captcha.Provider.YANDEX else Captcha.Provider.HCAPTCHA
            // The app hosts Yandex's widget on dodopizza.ru and hCaptcha's on no page at all.
            val page = if (provider == Captcha.Provider.YANDEX) "https://dodopizza.ru" else null
            return CaptchaNeeded(Captcha(provider, key, page, language.substringBefore('-')), key)
        }

        /** The text of a JSON field; JSON null and absence both give "". */
        fun str(o: JSONObject, key: String): String = if (o.isNull(key)) "" else o.optString(key)

        /** "+382 67 123 456" or "067123456" → "+38267123456" given the country's code "+382". */
        fun normalisePhone(raw: String, countryPrefix: String): String {
            val digits = raw.filter { it.isDigit() }
            val prefix = countryPrefix.filter { it.isDigit() }
            return when {
                raw.trim().startsWith("+") -> "+$digits"
                raw.trim().startsWith("00") -> "+" + digits.removePrefix("00")
                prefix.isNotEmpty() && !digits.startsWith(prefix) -> "+" + prefix + digits.trimStart('0')
                else -> "+$digits"
            }
        }
    }
}
