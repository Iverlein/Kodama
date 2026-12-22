package io.github.iverlein.kodama.core

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** The signed-in accounts, in private preferences; secrets sealed by [Secrets]. */
object AccountStore {
    private const val PREFS = "accounts"
    private const val KEY = "list"

    private val _accounts = MutableStateFlow<List<Account>>(emptyList())
    val accounts: StateFlow<List<Account>> = _accounts
    private var loaded = false

    @Synchronized
    fun load(context: Context): List<Account> {
        if (!loaded) {
            val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, "[]")!!
            val arr = JSONArray(raw)
            _accounts.value = (0 until arr.length()).mapNotNull { i ->
                val o = arr.getJSONObject(i)
                runCatching {
                    Account(
                        id = o.getString("id"),
                        connectorId = o.getString("connector"),
                        label = o.optString("label"),
                        secret = Secrets.open(o.getString("secret")),
                        extras = o.optJSONObject("extras") ?: JSONObject(),
                    )
                }.getOrNull()
            }
            loaded = true
        }
        return _accounts.value
    }

    @Synchronized
    fun add(context: Context, connectorId: String, new: NewAccount): Account {
        load(context)
        val account = Account(UUID.randomUUID().toString(), connectorId, new.label, new.secret, new.extras)
        save(context, _accounts.value + account)
        return account
    }

    @Synchronized
    fun remove(context: Context, id: String) {
        load(context)
        save(context, _accounts.value.filterNot { it.id == id })
    }

    @Synchronized
    fun updateExtras(context: Context, id: String, extras: JSONObject) {
        load(context)
        save(context, _accounts.value.map { if (it.id == id) it.copy(extras = extras) else it })
    }

    @Synchronized
    fun updateSecret(context: Context, id: String, secret: String) {
        load(context)
        save(context, _accounts.value.map { if (it.id == id) it.copy(secret = secret) else it })
    }

    private fun save(context: Context, list: List<Account>) {
        val arr = JSONArray()
        list.forEach {
            arr.put(
                JSONObject()
                    .put("id", it.id)
                    .put("connector", it.connectorId)
                    .put("label", it.label)
                    .put("secret", Secrets.seal(it.secret))
                    .put("extras", it.extras),
            )
        }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, arr.toString()).apply()
        _accounts.value = list
    }
}
