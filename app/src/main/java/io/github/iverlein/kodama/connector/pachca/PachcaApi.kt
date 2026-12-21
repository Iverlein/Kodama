package io.github.iverlein.kodama.connector.pachca

import android.os.Build
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * The part of Pachca's private client API (the one its Android app uses,
 * api.pachca.com/api/v3) that a notifier needs. Blocking calls: run them off
 * the main thread.
 */
class PachcaApi(private val sessionJwt: String? = null, private val profileId: Long? = null) {

    class HttpError(val code: Int, message: String) : IOException(message)

    data class Claim(val claimToken: String, val digits: String, val intervalSec: Int, val expiresAt: String)

    sealed interface TokenPoll {
        data class Waiting(val intervalSec: Int) : TokenPoll
        data class Done(val jwt: String, val accountId: Long) : TokenPoll
    }

    data class Profile(
        val id: Long,
        val socketJwt: String,
        val activityToken: String,
        val workspaceIds: List<String>,
        val nickname: String,
    )

    data class Settings(val chats: String, val personalChats: String, val threads: String)

    fun claimQr(code: String, deviceName: String): Claim {
        val body = JSONObject()
            .put("code", code)
            .put("device", JSONObject().put("name", deviceName).put("platform", "Android").put("app_version", PACHCA_VERSION))
        val d = (post("auth/qr/claim", body) as JSONObject).getJSONObject("data")
        return Claim(d.getString("claim_token"), d.optString("verification_digits"), d.optInt("interval", 2), d.optString("expires_at"))
    }

    fun pollQrToken(claimToken: String): TokenPoll {
        val req = build("auth/qr/token").post(JSONObject().put("claim_token", claimToken).toString().toRequestBody(JSON_TYPE)).build()
        val (code, json) = call(req)
        val o = json as? JSONObject ?: JSONObject()
        if (code == 200 && o.optString("jwt").isNotEmpty()) return TokenPoll.Done(o.getString("jwt"), o.getLong("account_id"))
        if (code == 202) return TokenPoll.Waiting(o.optJSONObject("data")?.optInt("interval", 2) ?: 2)
        throw HttpError(code, "QR sign-in: HTTP $code")
    }

    fun profile(): Profile {
        val ws = (get("workspaces") as JSONObject).getJSONArray("data").getJSONObject(0)
            .getJSONArray("workspaces").getJSONObject(0)
        val p = ws.getJSONObject("actual_profile")
        val ids = p.optJSONArray("workspace_ids") ?: JSONArray()
        return Profile(
            id = p.getLong("id"),
            socketJwt = p.getString("jwt"),
            activityToken = p.optString("token"),
            workspaceIds = (0 until ids.length()).map { ids.getString(it) },
            nickname = ws.optJSONObject("profile")?.optString("nickname").orEmpty(),
        )
    }

    fun settings(): Settings {
        val d = (get("notifications/settings") as JSONObject).getJSONObject("data")
        return Settings(d.optString("chats", "on"), d.optString("personal_chats", "on"), d.optString("threads", "only_mentions"))
    }

    /** The end of a snooze ("do not disturb") as ISO-8601, or null. */
    fun snoozeUntil(): String? =
        (get("notifications/snooze") as JSONObject).optJSONObject("data")?.let { if (it.isNull("until")) null else it.optString("until") }

    fun message(id: Long): JSONObject = get("messages/$id") as JSONObject

    fun chat(id: Long): JSONObject = get("chats/$id") as JSONObject

    fun users(ids: Collection<Long>): List<JSONObject> {
        val arr = (get("users", ids.map { "ids[]" to it.toString() }) as JSONObject).getJSONArray("data")
        return (0 until arr.length()).map { arr.getJSONObject(it) }
    }

    /** The newest [per] messages of a chat, oldest first. */
    fun messages(chatId: Long, per: Int): List<JSONObject> {
        val arr = get("messages", listOf("chat_id" to chatId.toString(), "per" to per.toString())) as? JSONArray ?: return emptyList()
        return (0 until arr.length()).map { arr.getJSONObject(it) }
    }

    fun unreadChatIds(): List<Long> {
        val arr = (get("chats/unread_ids") as JSONObject).optJSONArray("data") ?: return emptyList()
        return (0 until arr.length()).map { arr.getLong(it) }
    }

    private fun get(path: String, query: List<Pair<String, String>> = emptyList()): Any {
        val url = (BASE + path).toHttpUrl().newBuilder().apply { query.forEach { addQueryParameter(it.first, it.second) } }.build()
        val (code, json) = call(build(url.toString()).get().build())
        if (code !in 200..299) throw HttpError(code, "GET $path: HTTP $code")
        return json
    }

    private fun post(path: String, body: JSONObject): Any {
        val (code, json) = call(build(BASE + path).post(body.toString().toRequestBody(JSON_TYPE)).build())
        if (code !in 200..299) throw HttpError(code, "POST $path: HTTP $code")
        return json
    }

    private fun build(urlOrPath: String): Request.Builder {
        val url = if (urlOrPath.startsWith("https://")) urlOrPath else BASE + urlOrPath
        return Request.Builder().url(url)
            .header("User-Agent", USER_AGENT)
            .header("platform", "android")
            .header("x-api", "true")
            .header("x-version", "3.14")
            .header("Accept", "application/json")
            .apply {
                sessionJwt?.let { header("Authorization", "Bearer $it") }
                profileId?.let { header("user-id", it.toString()) }
            }
    }

    private fun call(req: Request): Pair<Int, Any> = client.newCall(req).execute().use { r ->
        val text = r.body?.string().orEmpty()
        val json: Any = if (text.isBlank()) JSONObject() else try {
            JSONTokener(text).nextValue()
        } catch (e: Exception) {
            if (r.isSuccessful) throw IOException("not JSON: ${text.take(80)}") else JSONObject()
        }
        r.code to json
    }

    companion object {
        const val BASE = "https://api.pachca.com/api/v3/"
        const val SOCKET_URL = "https://wss.pachca.com"
        /** The Pachca app version this client presents itself as. */
        const val PACHCA_VERSION = "2.75.2"
        private val JSON_TYPE = "application/json; charset=utf-8".toMediaType()
        val USER_AGENT = "${Build.MANUFACTURER} ${Build.PRODUCT}; ${Build.VERSION.RELEASE}; $PACHCA_VERSION"
        val client: OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(40, TimeUnit.SECONDS)
            .writeTimeout(20, TimeUnit.SECONDS)
            .build()

        /** The code in a Pachca sign-in QR: https://app.pachca.com/qr#CODE, or the bare code. */
        fun codeFromQr(text: String): String? {
            val t = text.trim()
            if (t.isEmpty()) return null
            val m = Regex("pachca\\.com/qr#(.+)$").find(t)
            if (m != null) return m.groupValues[1]
            return if (t.contains("/") || t.contains(" ")) null else t
        }
    }
}
