package io.github.iverlein.kodama.core

import android.content.Context
import io.github.iverlein.kodama.R
import org.json.JSONObject

/**
 * A service whose app gets its pushes only through Google or a vendor store.
 * A connector signs an account in and keeps a live connection for it; Kodama
 * runs every connection in one foreground service and turns what they report
 * into notifications that open the service's own app.
 */
interface Connector {
    /** Stable id, stored with each account: never change it. */
    val id: String

    /** The service's name as people know it. */
    val name: String

    /** The package of the service's own app, opened when a notification is tapped. */
    val appPackage: String?

    /** The name of the account's notification channel (messages, orders). */
    fun channelName(context: Context): String = context.getString(R.string.channel_messages)

    /**
     * Signs in, asking the person through [ui] for whatever the service needs
     * (a QR code, a phone number, an SMS code, a captcha). Throws with a
     * message the person can read when it fails.
     */
    suspend fun signIn(context: Context, ui: SignInUi): NewAccount

    fun connect(context: Context, account: Account, sink: Sink): Connection
}

/** The sign-in screen, as a connector sees it. */
interface SignInUi {
    /** Shows what is happening or what to do elsewhere; null clears it. */
    fun step(text: String?)

    /** Asks one question and suspends until it is answered; cancelled if the person backs out. */
    suspend fun ask(question: Question): String

    /** Shows a captcha and returns its token, or null if the person closed it. */
    suspend fun captcha(challenge: Captcha): String?
}

data class Question(
    val title: String,
    val hint: String = "",
    val kind: Kind,
    val choices: List<Choice> = emptyList(),
    val initial: String = "",
) {
    enum class Kind { QR, PHONE, CODE, TEXT, EMAIL, PASSWORD, CHOICE }
}

/** [notBeforeMillis]: when the service will take this answer; the button counts down until then. */
data class Choice(val value: String, val label: String, val notBeforeMillis: Long = 0)

/** A captcha a service demands before it answers. */
data class Captcha(
    val provider: Provider,
    val siteKey: String,
    /** The page the widget pretends to sit on; null for none, as mobile SDKs do. */
    val pageUrl: String?,
    val language: String,
) {
    enum class Provider { HCAPTCHA, YANDEX }
}

/** What a successful sign-in hands over to be stored. */
data class NewAccount(val label: String, val secret: String, val extras: JSONObject)

/** A stored account. [secret] is decrypted only in memory. */
data class Account(
    val id: String,
    val connectorId: String,
    val label: String,
    val secret: String,
    val extras: JSONObject,
)

interface Connection {
    fun start()
    fun stop()

    /** The network came back or changed: reconnect now rather than at the next backoff step. */
    fun kick()
}

enum class LinkState { CONNECTING, CONNECTED, WAITING, SIGNED_OUT }

/** Where a connection reports. Safe to call from any thread. */
interface Sink {
    fun post(note: Note)

    /** The conversation was read elsewhere: its notification goes. */
    fun dismiss(conversationKey: String)

    fun dismissAll()

    /** Shows or updates the notification of something under way (an order). */
    fun track(item: Tracked)

    /** The tracked thing is gone: its notification goes. */
    fun untrack(key: String)

    fun state(state: LinkState, detail: String? = null)

    /** Persists connector state (a cursor, a timestamp) with the account. */
    fun saveExtras(extras: JSONObject)

    /** Replaces the account's sealed secret, for a service that hands out new tokens on refresh. */
    fun saveSecret(secret: String)

    /**
     * Asks the person, by a notification, to solve a captcha, and suspends
     * until they do. Returns the token, or null if they closed it.
     */
    suspend fun captcha(challenge: Captcha): String?
}

/** One incoming message. */
data class Note(
    /** Stable per conversation: messages with the same key stack in one notification. */
    val conversationKey: String,
    /** The group's name; null for a one-to-one conversation. */
    val conversationTitle: String?,
    val sender: String,
    val text: String,
    val timeMillis: Long,
    /** Unique per message, for de-duplication. */
    val messageKey: String,
    /** A link the service's app opens at this message; null opens the app. */
    val openUri: String?,
)

/** The state of something under way, such as an order: one notification, updated in place. */
data class Tracked(
    val key: String,
    val title: String,
    val text: String,
    /** Steps done and steps in all, for a progress bar; null for none. */
    val progress: Pair<Int, Int>?,
    /** Still under way: the notification cannot be swiped away. */
    val ongoing: Boolean,
    /** Ring for this update; false updates silently. */
    val alert: Boolean,
    val timeMillis: Long,
    val openUri: String? = null,
)
