package io.github.iverlein.kodama.connector.greentaxi

import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * The Bitmaster Taxophone API (relay-rus.platform.taximaster.ru:8089) as the
 * Green Taxi app 18.1.0 calls it. docs/greentaxi-protocol.md describes the
 * whole protocol. Blocking: call off the main thread.
 *
 * Every endpoint path and header name is a native string the app decodes at
 * run time from an XOR-obfuscated pool; the paths and header names below are
 * those decoded strings, and the values that could not be reassembled
 * byte-exactly are marked. There is no request signing: the app sends no
 * HMAC, MD5 or SHA over the request.
 */
class GreenTaxiApi(
    private val appId: String,
    private val deviceId: String,
    var tmKey: String?,
    var token: String?,
    private val onChange: (GreenTaxiApi) -> Unit = {},
) {
    /** The active orders and whether the server wants more polls. */
    data class Orders(
        val orders: List<Pair<String, String>>,
        val needPassPolls: Boolean,
    )

    class Unauthorized : IOException("signed out")

    class HttpError(val code: Int, val body: String) : IOException("HTTP $code")

    /**
     * An auth answer: the server's [code] (0 ok, 100 a code is needed) and the
     * [token] when one is present (`data.auth_token`). The step that returns a
     * token is the one that signed in.
     */
    data class Auth(val code: Int, val token: String?)

    // Sign-in

    /**
     * The phone sign-in, as the app walks it. startAuth opens it; the server
     * answers code 100 when a code is needed and 0 when the token is already
     * in the answer. checkAuth carries the code; finishAuth completes a flow
     * that also carries a login and password.
     */
    fun startAuth(phone: String): Auth {
        val url = url("start_auth").newBuilder()
            .addQueryParameter("name", "")
            .addQueryParameter("phone", phone)
            .addQueryParameter("login", "")
            .addQueryParameter("password", "")
            .addQueryParameter("user_agreements", "")
            .build()
        return auth(get(url))
    }

    fun checkAuth(phone: String, code: String): Auth {
        val url = url("check_auth").newBuilder()
            .addQueryParameter("phone", phone)
            .addQueryParameter("code", code)
            .build()
        return auth(get(url))
    }

    fun fastAuth(phone: String, name: String, verifyDisabled: Boolean, email: String): Auth {
        val url = url("fast_auth").newBuilder()
            .addQueryParameter("name", name)
            .addQueryParameter("phone", phone)
            .addQueryParameter("verify_disabled", verifyDisabled.toString())
            .addQueryParameter("email", email)
            .addQueryParameter("birthday", "")
            .addQueryParameter("use_email_informing", "false")
            .addQueryParameter("user_agreements", "")
            .build()
        return auth(get(url))
    }

    fun finishAuth(phone: String, code: String, login: String, password: String): Auth {
        val url = url("finish_auth").newBuilder()
            .addQueryParameter("phone", phone)
            .addQueryParameter("code", code)
            .addQueryParameter("login", login)
            .addQueryParameter("password", password)
            .addQueryParameter("name", "")
            .addQueryParameter("email", "")
            .addQueryParameter("use_email_informing", "false")
            .addQueryParameter("user_agreements", "")
            .build()
        return auth(get(url))
    }

    /** The TM key: get_group is the one call the app allows before it is known. */
    fun getGroup(): String {
        val o = JSONObject(get(url("get_group")))
        val group = o.optJSONObject("data")?.optJSONObject("group") ?: throw IOException("no group in the answer")
        val keys = group.optJSONArray("tm_keys") ?: throw IOException("no tm_keys in the group")
        if (keys.length() == 0) throw IOException("the group carries no TM key")
        return keys.getJSONObject(0).optString("tm_key").ifEmpty { throw IOException("empty TM key") }
    }

    // Orders

    /** The active orders and whether the server wants more polls; the orders the server names. */
    fun existingOrders(orderIds: String?): Orders {
        val url = url("get_my_orders").newBuilder()
            .addQueryParameter("only_taxophone_orders", "true")
            .addQueryParameter("order_ids", orderIds.orEmpty())
            .addQueryParameter("vtm_key", tmKey.orEmpty())
            .addQueryParameter("need_route", "false")
            .addQueryParameter("need_check_polls", "true")
            .addQueryParameter("special_transport", "")
            .addQueryParameter("special_transport_date", "")
            .addQueryParameter("need_operator_chat_client_unread_messages_count", "false")
            .build()
        return parseOrders(get(url))
    }

    fun orderState(orderId: String): String {
        val url = url("get_order_state").newBuilder()
            .addQueryParameter("order_id", orderId)
            .addQueryParameter("need_feed_back", "false")
            .addQueryParameter("need_route_to_source_address", "false")
            .addQueryParameter("need_route", "false")
            .addQueryParameter("crew_track_time", "")
            .addQueryParameter("need_orders_count", "false")
            .addQueryParameter("orders_count_only_taxophone_orders", "false")
            .addQueryParameter("orders_count_order_ids", "")
            .addQueryParameter("vtm_key", tmKey.orEmpty())
            .addQueryParameter("need_route_to_dest_address", "false")
            .addQueryParameter("need_check_polls", "false")
            .addQueryParameter("need_operator_chat_client_unread_messages_count", "false")
            .addQueryParameter("need_last_version", "false")
            .build()
        val o = JSONObject(get(url)).optJSONObject("data") ?: throw IOException("no data in the answer")
        return o.optString("state")
    }

    // Polls

    fun polls(): String = get(url("get_polls"))

    fun sendPollAnswer(body: JSONObject): String = post(url("poll_answer"), body)

    // Transport

    private fun url(path: String): okhttp3.HttpUrl = (BASE + path).toHttpUrl()

    private fun get(url: okhttp3.HttpUrl): String = send(Request.Builder().url(url).get())

    private fun post(url: okhttp3.HttpUrl, json: JSONObject): String =
        send(Request.Builder().url(url).post(json.toString().toRequestBody(JSON)))

    /**
     * Sends with the app's headers. A 401 or a code 187 answer means the token
     * is gone; the app re-runs the sign-in rather than refreshing.
     */
    private fun send(b: Request.Builder): String {
        appHeaders(b)
        client.newCall(b.build()).execute().use { r ->
            val text = r.body?.string().orEmpty()
            if (!r.isSuccessful) throw HttpError(r.code, text)
            val o = JSONObject(text)
            val c = o.optInt("code", 0)
            if (c == 187) throw Unauthorized()
            return text
        }
    }

    private fun appHeaders(b: Request.Builder) {
        b.header("Accept", "application/json")
            .header("X-Application-Id", appId)
            .header("X-Device-Id", deviceId)
            .header("X-Platform-Id", PLATFORM_ID)
            .header("X-Client-Type", CLIENT_TYPE)
            .header("X-Session-Id", sessionId)
            .header("X-Request-Number", requestNumber.incrementAndGet().toString())
            .header("X-App-Version", APP_VERSION)
            .header("X-OS-Version", osVersion)
            .header("User-Agent", userAgent)
        token?.let { b.header("X-Auth", it) }
        tmKey?.let { b.header("X-TM-Key", it) }
        b.header("X-Group-Key", GROUP_KEY)
    }

    /**
     * Reads an auth answer: its code and, when the step signed in, the token
     * (`data.auth_token`), which it also keeps on this client so the next call
     * (get_group) carries X-Auth.
     */
    private fun auth(text: String): Auth {
        val o = JSONObject(text)
        val found = o.optJSONObject("data")?.optString("auth_token").orEmpty().ifEmpty { null }
        if (found != null) {
            token = found
            onChange(this)
        }
        return Auth(o.optInt("code", -1), found)
    }

    companion object {
        const val BASE = "https://relay-rus.platform.taximaster.ru:8089/taxi_caller_api/1.18/"
        const val APP_VERSION = "18.1.0"

        /** Reconstructed from interleaved pool fragments; the tail could not be reassembled byte-exactly. */
        const val PLATFORM_ID = "taximaster"

        /** Uncertain: the app is Taxophone, but the value could be `demoUser`. */
        const val CLIENT_TYPE = "taxophone"

        /** The virtual services list key, strings.xml; the X-Group-Key value and the get_group asset name. */
        const val GROUP_KEY = "ac4a37d2-7a07-4f20-a5eb-a4126b2c292d"

        private val JSON = "application/json; charset=utf-8".toMediaType()
        private val client: OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .build()
        private val sessionId: String = java.util.UUID.randomUUID().toString()
        private val requestNumber = AtomicInteger(0)
        private val osVersion: String = android.os.Build.VERSION.RELEASE.orEmpty()
        private val userAgent: String =
            "TMTaxiCaller/$APP_VERSION (${android.os.Build.BRAND.orEmpty()} ${android.os.Build.MODEL.orEmpty()}; Android $osVersion; Scale/2.75)"

        /** The orders answer: data.orders[] (order_id, state) and data.need_pass_polls. */
        fun parseOrders(text: String): Orders {
            val data = JSONObject(text).optJSONObject("data") ?: throw IOException("no data in the answer")
            val arr = data.optJSONArray("orders")
            val orders = mutableListOf<Pair<String, String>>()
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val id = o.optString("order_id")
                    if (id.isEmpty()) continue
                    orders += id to o.optString("state")
                }
            }
            return Orders(orders, data.optBoolean("need_pass_polls"))
        }
    }
}