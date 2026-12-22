package io.github.iverlein.kodama.core

import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.os.IBinder
import androidx.core.app.ServiceCompat
import io.github.iverlein.kodama.R
import org.json.JSONObject

/**
 * The one foreground service: a live connection per account. Android lets a
 * process keep a socket open through Doze only while it runs a foreground
 * service and is exempt from battery optimisation.
 */
class BridgeService : Service() {
    private val connections = HashMap<String, Pair<Account, Connection>>()
    private var callback: ConnectivityManager.NetworkCallback? = null
    private var network: Network? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        Notifier.ensureBaseChannels(this)
        ServiceCompat.startForeground(
            this, Notifier.STATUS_ID, Notifier.status(this, getString(R.string.status_connecting)),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING,
        )
        val cm = getSystemService(ConnectivityManager::class.java)
        val cb = object : ConnectivityManager.NetworkCallback() {
            // The first call only reports the network there is; a different one later
            // means the sockets were on a path that no longer exists.
            override fun onAvailable(network: Network) {
                val before = this@BridgeService.network
                this@BridgeService.network = network
                if (before != null && before != network) kickAll()
            }
        }
        cm.registerDefaultNetworkCallback(cb)
        callback = cb
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        syncConnections()
        return START_STICKY
    }

    override fun onDestroy() {
        callback?.let { getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(it) }
        synchronized(connections) {
            connections.values.forEach { it.second.stop() }
            connections.clear()
        }
        super.onDestroy()
    }

    private fun kickAll() = synchronized(connections) { connections.values.forEach { it.second.kick() } }

    private fun syncConnections() {
        val accounts = AccountStore.load(this)
        synchronized(connections) {
            val wanted = accounts.associateBy { it.id }
            (connections.keys - wanted.keys).forEach { id ->
                connections.remove(id)?.second?.stop()
                Bridge.drop(id)
            }
            accounts.filter { it.id !in connections }.forEach { account ->
                val connector = Connectors.byId(account.connectorId) ?: return@forEach
                Notifier.ensureAccountChannel(this, account)
                val conn = connector.connect(this, account, SinkImpl(account))
                connections[account.id] = account to conn
                Bridge.set(account.id, LinkState.CONNECTING, null)
                conn.start()
            }
        }
        if (accounts.isEmpty()) {
            stopSelf()
        } else {
            updateStatus()
        }
    }

    private fun updateStatus() {
        val states = Bridge.status.value
        val accounts = synchronized(connections) { connections.values.map { it.first } }
        val text = accounts.joinToString(" · ") { a ->
            val name = Connectors.byId(a.connectorId)?.name ?: a.connectorId
            val s = when (states[a.id]?.state) {
                LinkState.CONNECTED -> getString(R.string.state_connected)
                LinkState.SIGNED_OUT -> getString(R.string.state_signed_out)
                LinkState.WAITING -> getString(R.string.state_waiting)
                else -> getString(R.string.state_connecting)
            }
            "$name: $s"
        }
        getSystemService(NotificationManager::class.java).notify(Notifier.STATUS_ID, Notifier.status(this, text))
    }

    private inner class SinkImpl(private var account: Account) : Sink {
        private val ctx: Context get() = this@BridgeService

        override fun post(note: Note) = Notifier.post(ctx, account, note)

        override fun dismiss(conversationKey: String) = Notifier.dismiss(ctx, account, conversationKey)

        override fun dismissAll() = Notifier.dismissAll(ctx, account)

        override fun track(item: Tracked) = Notifier.track(ctx, account, item)

        override fun untrack(key: String) = Notifier.untrack(ctx, account, key)

        override suspend fun captcha(challenge: Captcha): String? {
            val name = Connectors.byId(account.connectorId)?.name ?: account.connectorId
            return CaptchaBroker.solveLater(ctx, account, ctx.getString(R.string.captcha_title, name), challenge)
        }

        override fun state(state: LinkState, detail: String?) {
            val before = Bridge.status.value[account.id]?.state
            Bridge.set(account.id, state, detail)
            if (state == LinkState.SIGNED_OUT && before != LinkState.SIGNED_OUT) Notifier.signedOut(ctx, account)
            updateStatus()
        }

        override fun saveExtras(extras: JSONObject) {
            account = account.copy(extras = extras)
            AccountStore.updateExtras(ctx, account.id, extras)
        }

        override fun saveSecret(secret: String) {
            account = account.copy(secret = secret)
            AccountStore.updateSecret(ctx, account.id, secret)
        }
    }

    companion object {
        /** Starts the service, or makes a running one pick up added and removed accounts. */
        fun sync(context: Context) {
            context.startForegroundService(Intent(context, BridgeService::class.java))
        }
    }
}
