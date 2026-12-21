package io.github.iverlein.kodama.connector.pachca

import android.content.Context
import io.github.iverlein.kodama.R
import io.github.iverlein.kodama.core.Account
import io.github.iverlein.kodama.core.Connection
import io.github.iverlein.kodama.core.LinkState
import io.github.iverlein.kodama.core.Note
import io.github.iverlein.kodama.core.Sink
import io.socket.client.IO
import io.socket.client.Socket
import io.socket.engineio.client.transports.WebSocket
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.net.URI
import java.time.Instant
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * One Pachca account's live link: the Socket.IO connection to wss.pachca.com
 * that Pachca's own app keeps while it is open. A "message.created" event
 * carries only ids; the message, the chat and the author are read over REST,
 * Pachca's notification settings decide whether it rings, and a "chat.read"
 * by the person clears the chat's notification.
 */
class PachcaConnection(
    private val context: Context,
    account: Account,
    private val sink: Sink,
) : Connection {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val jwt = account.secret
    private var extras = JSONObject(account.extras.toString())
    private var api = PachcaApi(jwt, extras.optLong("profile_id").takeIf { it > 0 })
    @Volatile private var profile: PachcaApi.Profile? = null
    @Volatile private var settings = PachcaApi.Settings(PachcaRules.ON, PachcaRules.ON, PachcaRules.ONLY_MENTIONS)
    @Volatile private var snoozeUntil = 0L
    @Volatile private var socket: Socket? = null
    @Volatile private var stopped = false
    @Volatile private var connected = false
    private var openJob: Job? = null
    private var connectErrors = 0
    private var lastAlive = extras.optLong(LAST_ALIVE, 0)
    private var lastSaved = 0L
    private val names = ConcurrentHashMap<Long, String>()
    private val seen = object : LinkedHashMap<Long, Boolean>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, Boolean>?) = size > 2000
    }
    private val events = Channel<JSONObject>(Channel.UNLIMITED)

    private val me get() = profile?.id ?: extras.optLong("profile_id")

    override fun start() {
        scope.launch { for (e in events) runCatching { handle(e) } }
        scope.launch {
            while (isActive) {
                delay(60_000)
                if (connected) alive()
            }
        }
        scope.launch {
            while (isActive) {
                delay(30 * 60_000L)
                if (connected) runCatching { refreshSettings() }
            }
        }
        open()
    }

    override fun stop() {
        stopped = true
        closeSocket()
        scope.cancel()
    }

    override fun kick() {
        if (!stopped) open()
    }

    @Synchronized
    private fun open() {
        openJob?.cancel()
        openJob = scope.launch {
            var backoff = 2_000L
            while (isActive && !stopped) {
                sink.state(LinkState.CONNECTING)
                try {
                    val p = PachcaApi(jwt).profile()
                    profile = p
                    api = PachcaApi(jwt, p.id)
                    if (extras.optLong("profile_id") != p.id) save { put("profile_id", p.id).put("nickname", p.nickname) }
                    refreshSettings()
                    openSocket(p)
                    return@launch
                } catch (e: PachcaApi.HttpError) {
                    if (e.code == 401 || e.code == 403) {
                        sink.state(LinkState.SIGNED_OUT, e.message)
                        return@launch
                    }
                    sink.state(LinkState.WAITING, e.message)
                } catch (e: Exception) {
                    sink.state(LinkState.WAITING, e.message ?: e.javaClass.simpleName)
                }
                delay(backoff)
                backoff = (backoff * 2).coerceAtMost(300_000L)
            }
        }
    }

    private fun refreshSettings() {
        settings = api.settings()
        snoozeUntil = parseTime(api.snoozeUntil())
    }

    private fun closeSocket() {
        socket?.let {
            it.off()
            it.disconnect()
            it.close()
        }
        socket = null
        connected = false
    }

    private fun openSocket(p: PachcaApi.Profile) {
        closeSocket()
        val opts = IO.Options().apply {
            path = "/socket.io"
            transports = arrayOf(WebSocket.NAME)
            query = "token=${p.socketJwt}&workspace_ids=${p.workspaceIds.joinToString(",")}&device_id=${UUID.randomUUID()}"
            forceNew = true
            reconnection = true
            reconnectionDelay = 2_000
            reconnectionDelayMax = 60_000
            randomizationFactor = 0.5
            timeout = 20_000
            callFactory = PachcaApi.client
            webSocketFactory = PachcaApi.client
            extraHeaders = mapOf("User-Agent" to listOf(PachcaApi.USER_AGENT))
        }
        val s = IO.socket(URI(PachcaApi.SOCKET_URL), opts)
        s.on(Socket.EVENT_CONNECT) {
            connectErrors = 0
            connected = true
            s.emit("subscribe", "/activity/${p.id}${p.activityToken}")
            s.emit("subscribe", "/device/$jwt")
            sink.state(LinkState.CONNECTED)
            scope.launch {
                runCatching { catchUp() }
                alive(force = true)
            }
        }
        s.on(Socket.EVENT_DISCONNECT) {
            if (connected) alive(force = true)
            connected = false
            if (!stopped) sink.state(LinkState.WAITING)
        }
        s.on(Socket.EVENT_CONNECT_ERROR) { args ->
            connected = false
            sink.state(LinkState.WAITING, args.firstOrNull()?.toString())
            // A socket that keeps refusing may hold a stale credential: start over from the profile.
            if (++connectErrors >= 5 && !stopped) {
                connectErrors = 0
                scope.launch { open() }
            }
        }
        s.on("activity") { args -> args.forEach { if (it is JSONObject) events.trySend(it) } }
        s.on("device_expired") {
            sink.state(LinkState.SIGNED_OUT)
            scope.launch { closeSocket() }
        }
        socket = s
        s.connect()
    }

    private fun alive(force: Boolean = false) {
        lastAlive = System.currentTimeMillis()
        if (force || lastAlive - lastSaved > 60_000) {
            lastSaved = lastAlive
            save { put(LAST_ALIVE, lastAlive) }
        }
    }

    @Synchronized
    private fun save(change: JSONObject.() -> Unit) {
        extras = JSONObject(extras.toString()).apply(change)
        sink.saveExtras(extras)
    }

    private fun handle(e: JSONObject) {
        when (e.optString("key")) {
            "message.created" -> e.optJSONObject("trackable")?.let { onMessage(it) }
            "chat.read" -> if (e.optLong("user_id") == me) sink.dismiss(e.optLong("chat_id").toString())
            "chats.read_all" -> sink.dismissAll()
            "notifications_snooze.updated" -> snoozeUntil = parseTime(str(e, "until"))
            "user_settings.update" -> runCatching { refreshSettings() }
        }
    }

    private fun onMessage(tr: JSONObject) {
        val msgId = tr.optLong("message_id")
        val chatId = tr.optLong("chat_id")
        if (tr.optLong("user_id") == me) {
            // Written from another device: the chat is read there.
            sink.dismiss(chatId.toString())
            return
        }
        if (!firstSight(msgId) || snoozed()) return
        notifyFor(api.message(msgId), api.chat(chatId))
    }

    /** Messages that came while the link was down, for chats Pachca still counts as unread. */
    private fun catchUp() {
        val since = lastAlive
        if (since <= 0) return
        for (chatId in api.unreadChatIds().take(30)) {
            if (snoozed()) return
            val chat = api.chat(chatId)
            if (parseTime(str(chat, "last_message_at")) <= since) continue
            val n = chat.optInt("unread_messages_count", 1).coerceIn(1, 5)
            for (m in api.messages(chatId, n)) {
                if (m.optLong("user_id") == me) continue
                if (parseTime(str(m, "created_at")) <= since) continue
                if (!firstSight(m.optLong("id"))) continue
                notifyFor(m, chat)
            }
        }
    }

    private fun notifyFor(msg: JSONObject, chat: JSONObject) {
        if (!msg.isNull("deleted_at")) return
        val chatId = chat.optLong("id")
        val msgId = msg.optLong("id")
        val personal = chat.optBoolean("personal")
        val thread = str(chat, "parent_entity_type") == "thread"
        val text = str(msg, "text")
        val mentioned = PachcaRules.mentioned(text, profile?.nickname ?: extras.optString("nickname"), me, marks(msg))
        val mode = PachcaRules.mode(settings, personal, thread)
        if (!PachcaRules.shouldNotify(mode, chat.optBoolean("muted"), mentioned)) return

        val sender = str(msg, "display_name").ifBlank {
            if (personal) chat.optJSONObject("personal_interlocutor")?.let { str(it, "display_name") }.orEmpty() else ""
        }.ifBlank { userName(msg.optLong("user_id")) }
        val chatName = str(chat, "name")
        val title = when {
            personal -> null
            thread -> if (chatName.isBlank()) context.getString(R.string.pachca_thread) else context.getString(R.string.pachca_thread_in, chatName)
            else -> chatName.ifBlank { context.getString(R.string.pachca_chat) }
        }
        sink.post(
            Note(
                conversationKey = chatId.toString(),
                conversationTitle = title,
                sender = sender,
                text = preview(msg),
                timeMillis = parseTime(str(msg, "created_at")).takeIf { it > 0 } ?: System.currentTimeMillis(),
                messageKey = msgId.toString(),
                openUri = "https://app.pachca.com/chats/$chatId?message=$msgId",
            ),
        )
    }

    private fun marks(msg: JSONObject): List<PachcaRules.Mark> {
        val arr = msg.optJSONArray("markup") ?: return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            val m = arr.optJSONObject(i) ?: return@mapNotNull null
            val a = m.optJSONObject("attributes") ?: JSONObject()
            PachcaRules.Mark(str(m, "style"), str(a, "type"), a.optLong("id"))
        }
    }

    private fun preview(msg: JSONObject): String {
        val t = str(msg, "text").trim()
        if (t.isNotEmpty()) return t.take(1000)
        val res = when {
            !msg.isNull("voice_content") -> R.string.pachca_voice
            msg.optInt("images_count") > 0 -> R.string.pachca_photo
            msg.optInt("videos_count") > 0 -> R.string.pachca_video
            msg.optInt("files_count") > 0 -> R.string.pachca_file
            !msg.isNull("sticker") -> R.string.pachca_sticker
            !msg.isNull("forwarding") -> R.string.pachca_forwarded
            else -> R.string.pachca_message
        }
        return context.getString(res)
    }

    private fun userName(id: Long): String = names.getOrPut(id) {
        runCatching {
            api.users(listOf(id)).firstOrNull()?.let { u ->
                str(u, "display_name").ifBlank { listOf(str(u, "name"), str(u, "last_name")).filter { it.isNotBlank() }.joinToString(" ") }
            }
        }.getOrNull()?.takeIf { it.isNotBlank() } ?: context.getString(R.string.pachca_someone)
    }

    @Synchronized
    private fun firstSight(msgId: Long): Boolean = seen.put(msgId, true) == null

    private fun snoozed() = snoozeUntil > System.currentTimeMillis()

    companion object {
        const val LAST_ALIVE = "last_alive"

        /** org.json gives "null" for a JSON null through optString; this gives "". */
        fun str(o: JSONObject, key: String): String = if (o.isNull(key)) "" else o.optString(key)

        fun parseTime(iso: String?): Long =
            if (iso.isNullOrBlank()) 0 else runCatching { Instant.parse(iso).toEpochMilli() }.getOrDefault(0)
    }
}
