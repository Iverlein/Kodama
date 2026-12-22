package io.github.iverlein.kodama.connector.greentaxi

import android.content.Context
import io.github.iverlein.kodama.R
import io.github.iverlein.kodama.core.Account
import io.github.iverlein.kodama.core.Connection
import io.github.iverlein.kodama.core.Connector
import io.github.iverlein.kodama.core.NewAccount
import io.github.iverlein.kodama.core.Question
import io.github.iverlein.kodama.core.SignInUi
import io.github.iverlein.kodama.core.Sink
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.util.UUID

/**
 * Green Taxi (the Bitmaster Taxophone client `taximaster.tmtaxicaller.id3435`).
 * Its app pushes order states only through Google; Kodama signs in by phone and
 * SMS code like the app and follows the user's orders by polling.
 *
 * The app makes its own application id and device id once and keeps them; so
 * does Kodama, in the account's extras. After the code is accepted the server
 * returns the auth token; get_group then returns the TM key the other calls
 * carry (it is per company, not hard-coded).
 */
object GreenTaxiConnector : Connector {
    override val id = "greentaxi"
    override val name = "Green Taxi"
    override val appPackage = "com.taximaster.taxophone"

    override fun channelName(context: Context) = context.getString(R.string.channel_orders)

    const val APP_ID = "app_id"
    const val DEVICE_ID = "device_id"
    const val TM_KEY = "tm_key"
    const val SEEN = "seen"

    override suspend fun signIn(context: Context, ui: SignInUi): NewAccount = withContext(Dispatchers.IO) {
        val phone = ui.ask(
            Question(
                title = context.getString(R.string.greentaxi_phone),
                hint = context.getString(R.string.greentaxi_phone_hint),
                kind = Question.Kind.PHONE,
            ),
        ).trim()

        val appId = UUID.randomUUID().toString()
        val deviceId = UUID.randomUUID().toString()
        val api = GreenTaxiApi(appId = appId, deviceId = deviceId, tmKey = null, token = null)

        // The server demands X-TM-Key on every call, sign-in included; get_group
        // is the one call allowed before the key is known, so it comes first and
        // its TM key is set on the client for the auth calls that follow.
        ui.step(context.getString(R.string.greentaxi_sending_code))
        val tmKey = readable(context) { api.getGroup() }
        api.tmKey = tmKey

        // start_auth sends the SMS and answers code 0 "OK" (or 100); it carries
        // the token itself only when the account needs no verification. So a
        // token here finishes the sign-in, and its absence means a code is next.
        val started = readable(context) { api.startAuth(phone) }

        var token = started.token
        if (token == null) {
            ui.step(null)
            val code = ui.ask(
                Question(
                    title = context.getString(R.string.greentaxi_code),
                    hint = context.getString(R.string.greentaxi_code_hint, phone),
                    kind = Question.Kind.CODE,
                ),
            )
            ui.step(context.getString(R.string.signing_in))
            val checked = readable(context) { api.checkAuth(phone, code.filter { it.isDigit() }) }
            token = checked.token ?: throw IllegalStateException(context.getString(R.string.greentaxi_bad_code))
        }

        val extras = JSONObject()
            .put(APP_ID, appId)
            .put(DEVICE_ID, deviceId)
            .put(TM_KEY, tmKey)
            .put(SEEN, JSONObject())
        NewAccount(phone, token, extras)
    }

    override fun connect(context: Context, account: Account, sink: Sink): Connection =
        GreenTaxiConnection(context.applicationContext, account, sink)

    /** Runs a call and turns its failure into a sentence the person can read. */
    private fun <T> readable(context: Context, block: () -> T): T = try {
        block()
    } catch (_: GreenTaxiApi.Unauthorized) {
        throw IllegalStateException(context.getString(R.string.greentaxi_bad_code))
    } catch (e: GreenTaxiApi.HttpError) {
        throw IllegalStateException(context.getString(R.string.greentaxi_error, e.code, e.body.take(200)))
    }
}
