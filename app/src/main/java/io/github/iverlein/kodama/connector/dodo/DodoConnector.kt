package io.github.iverlein.kodama.connector.dodo

import android.content.Context
import android.telephony.TelephonyManager
import io.github.iverlein.kodama.R
import io.github.iverlein.kodama.core.Account
import io.github.iverlein.kodama.core.Choice
import io.github.iverlein.kodama.core.Connection
import io.github.iverlein.kodama.core.Connector
import io.github.iverlein.kodama.core.NewAccount
import io.github.iverlein.kodama.core.Question
import io.github.iverlein.kodama.core.Sink
import io.github.iverlein.kodama.core.SignInUi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.util.Locale
import java.util.UUID

/**
 * Dodo Pizza. Its app pushes order states only through Google; Kodama signs in
 * by SMS code like the app and looks at the user's orders, every 15 seconds
 * while one is being made or brought.
 */
object DodoConnector : Connector {
    override val id = "dodo"
    override val name = "Dodo Pizza"
    override val appPackage = "ru.dodopizza.app"

    override fun channelName(context: Context) = context.getString(R.string.channel_orders)

    const val COUNTRY = "country"
    const val BASE_URL = "base_url"
    const val DEVICE_ID = "device_id"
    const val LANGUAGE = "language"
    const val SEEN = "seen"

    fun language(): String = Locale.getDefault().toLanguageTag()

    override suspend fun signIn(context: Context, ui: SignInUi): NewAccount = withContext(Dispatchers.IO) {
        val lang = language()
        ui.step(context.getString(R.string.dodo_loading_countries))
        val here = context.getSystemService(TelephonyManager::class.java)?.networkCountryIso.orEmpty().uppercase()
        // The country the phone is in comes first.
        val countries = DodoApi.countries(lang).sortedWith(compareBy({ it.isoName != here }, { it.name }))
        ui.step(null)
        val code = ui.ask(
            Question(
                title = context.getString(R.string.dodo_country),
                kind = Question.Kind.CHOICE,
                choices = countries.map { Choice(it.code, it.name) },
                initial = countries.firstOrNull { it.isoName == here }?.code.orEmpty(),
            ),
        )
        val country = countries.first { it.code == code }
        val raw = ui.ask(
            Question(
                title = context.getString(R.string.dodo_phone),
                hint = context.getString(R.string.dodo_phone_hint, country.phoneMask.ifEmpty { country.phoneCode }),
                kind = Question.Kind.PHONE,
                initial = country.phoneCode,
            ),
        )
        val phone = DodoApi.normalisePhone(raw, country.phoneCode)
        val deviceId = UUID.randomUUID().toString()
        val api = DodoApi(country.baseUrl, country.code, deviceId, lang)

        ui.step(context.getString(R.string.dodo_sending_sms))
        withCaptcha(ui::captcha) { v ->
            try {
                api.sendPinCode(phone, v)
            } catch (_: DodoApi.Blocked) {
                throw IllegalStateException(context.getString(R.string.dodo_blocked))
            } catch (e: DodoApi.HttpError) {
                throw IllegalStateException(
                    when (e.code) {
                        422 -> context.getString(R.string.dodo_no_sms_country)
                        429 -> context.getString(R.string.dodo_too_often, e.retryAfterSec ?: 60)
                        else -> context.getString(R.string.dodo_error, e.code, e.body.take(200))
                    },
                )
            }
        }
        ui.step(null)
        val pin = ui.ask(
            Question(
                title = context.getString(R.string.dodo_code),
                hint = context.getString(R.string.dodo_code_hint, phone),
                kind = Question.Kind.CODE,
            ),
        )
        ui.step(context.getString(R.string.signing_in))
        val token = withCaptcha(ui::captcha) { v ->
            try {
                api.authorize(phone, pin.filter { it.isDigit() }, v)
            } catch (_: DodoApi.Blocked) {
                throw IllegalStateException(context.getString(R.string.dodo_blocked))
            } catch (e: DodoApi.HttpError) {
                throw IllegalStateException(context.getString(R.string.dodo_error, e.code, e.body.take(200)))
            }
        }
        val extras = JSONObject()
            .put(COUNTRY, country.code)
            .put(BASE_URL, country.baseUrl)
            .put(DEVICE_ID, deviceId)
            .put(LANGUAGE, lang)
            .put(SEEN, JSONObject())
        NewAccount(phone, token, extras)
    }

    override fun connect(context: Context, account: Account, sink: Sink): Connection =
        DodoConnection(context.applicationContext, account, sink)

    /** Runs [block]; when Dodo asks for a captcha, has it solved and repeats, five times at most as the app does. */
    suspend fun <T> withCaptcha(solve: suspend (io.github.iverlein.kodama.core.Captcha) -> String?, block: (DodoApi.Verification?) -> T): T {
        var v: DodoApi.Verification? = null
        repeat(5) {
            try {
                return block(v)
            } catch (c: DodoApi.CaptchaNeeded) {
                val token = solve(c.captcha) ?: throw CaptchaClosed()
                v = DodoApi.Verification(token, c.verificationKey)
            }
        }
        return block(v)
    }

    class CaptchaClosed : IllegalStateException("captcha closed")
}
