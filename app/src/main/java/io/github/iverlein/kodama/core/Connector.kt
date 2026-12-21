package io.github.iverlein.kodama.core

import android.content.Context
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

    /** What the person must do before scanning or pasting: where the QR code or link is. */
    fun signInHint(context: Context): String

    /**
     * Signs in with what was scanned or pasted. [onStep] shows the person what
     * to do next (confirm on another device, compare digits). Blocking: run it
     * off the main thread.
     */
    suspend fun signIn(context: Context, input: String, onStep: (String) -> Unit): NewAccount

    fun connect(context: Context, account: Account, sink: Sink): Connection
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

    fun state(state: LinkState, detail: String? = null)

    /** Persists connector state (a cursor, a timestamp) with the account. */
    fun saveExtras(extras: JSONObject)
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
