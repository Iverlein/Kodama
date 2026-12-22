package io.github.iverlein.kodama.connector.glovo

import android.content.Context
import io.github.iverlein.kodama.R
import io.github.iverlein.kodama.core.Account
import io.github.iverlein.kodama.core.Choice
import io.github.iverlein.kodama.core.Connection
import io.github.iverlein.kodama.core.Connector
import io.github.iverlein.kodama.core.NewAccount
import io.github.iverlein.kodama.core.Question
import io.github.iverlein.kodama.core.SignInUi
import io.github.iverlein.kodama.core.Sink
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.util.Locale

/**
 * Glovo. Its app pushes order states only through Google; Kodama signs in
 * with email and password like the app, passes the second factor Glovo asks
 * of a new device, and follows the user's orders through Glovo's tracking.
 */
object GlovoConnector : Connector {
    override val id = "glovo"
    override val name = "Glovo"
    override val appPackage = "com.glovo"

    override fun channelName(context: Context) = context.getString(R.string.channel_orders)

    const val DEVICE_URN = "device_urn"
    const val LANGUAGE = "language"
    const val SEEN = "seen"

    /** Answers that ask for another code: this and the way's name (SMS, WHATSAPP, TTS). */
    private const val WAY = "kodama:way:"
    private const val START_OVER = "kodama:over"

    /** The languages Glovo writes order states in; others get English. */
    private val LANGUAGES = setOf("en", "es", "ca", "eu", "fr", "it", "pt", "pl", "ro", "bg", "hr", "sr", "uk", "ru", "ka", "hy", "kk", "ky", "ar")

    fun language(): String = Locale.getDefault().language.takeIf { it in LANGUAGES } ?: "en"

    override suspend fun signIn(context: Context, ui: SignInUi): NewAccount = withContext(Dispatchers.IO) {
        val email = ui.ask(
            Question(
                title = context.getString(R.string.glovo_email),
                hint = context.getString(R.string.glovo_email_hint),
                kind = Question.Kind.EMAIL,
            ),
        )
        val password = ui.ask(Question(title = context.getString(R.string.glovo_password), kind = Question.Kind.PASSWORD))
        val api = GlovoApi(language(), deviceUrn = null, session = null)
        ui.step(context.getString(R.string.signing_in))
        val login = readable(context) {
            api.registerDevice()
            api.login(email.trim(), password)
        }
        val session = when (login) {
            is GlovoApi.Login.Done -> login.session
            is GlovoApi.Login.SecondFactor -> secondFactor(context, ui, api, login.token) { api.login(email.trim(), password) }
        }
        val extras = JSONObject()
            .put(DEVICE_URN, api.deviceUrn)
            .put(LANGUAGE, language())
            .put(SEEN, JSONObject())
        NewAccount(email.trim(), session.toJson(), extras)
    }

    /**
     * Has the code sent and asks for it until one is accepted. Glovo walks
     * from SMS to a voice call one step at a time and makes each step wait;
     * the buttons are the steps it offers now. When it has none left,
     * [signInAgain] gets a new token and the walk starts over.
     */
    private suspend fun secondFactor(
        context: Context,
        ui: SignInUi,
        api: GlovoApi,
        firstToken: String,
        signInAgain: () -> GlovoApi.Login,
    ): GlovoApi.Session {
        var token = firstToken
        ui.step(context.getString(R.string.glovo_sending_code))
        var sent = readable(context) { api.startCode(token) }
        var readyAt = readyAt(sent)
        var problem: String? = null
        while (true) {
            ui.step(null)
            val how = when (sent.method) {
                "WHATSAPP" -> context.getString(R.string.glovo_by_whatsapp)
                "TTS" -> context.getString(R.string.glovo_by_call)
                else -> context.getString(R.string.glovo_by_sms)
            }
            val ways = GlovoRules.codeWays(sent).map { way ->
                val label = when (way) {
                    "WHATSAPP" -> R.string.glovo_send_whatsapp
                    "TTS" -> R.string.glovo_send_call
                    else -> R.string.glovo_send_sms
                }
                Choice(WAY + way, context.getString(label), readyAt)
            }
            val answer = ui.ask(
                Question(
                    title = context.getString(R.string.glovo_code),
                    hint = listOfNotNull(problem, context.getString(R.string.glovo_code_hint, sent.codeLength, sent.phoneTail, how)).joinToString("\n"),
                    kind = Question.Kind.CODE,
                    choices = ways + Choice(START_OVER, context.getString(R.string.glovo_start_over), readyAt),
                ),
            )
            problem = null
            try {
                if (answer == START_OVER) {
                    ui.step(context.getString(R.string.signing_in))
                    when (val login = readable(context) { signInAgain() }) {
                        is GlovoApi.Login.Done -> return login.session
                        is GlovoApi.Login.SecondFactor -> token = login.token
                    }
                    ui.step(context.getString(R.string.glovo_sending_code))
                    sent = readable(context) { api.startCode(token) }
                    readyAt = readyAt(sent)
                } else if (answer.startsWith(WAY)) {
                    ui.step(context.getString(R.string.glovo_sending_code))
                    val again = readable(context) { api.nextCode(token, answer.removePrefix(WAY)) }
                    sent = again.copy(codeLength = sent.codeLength, phoneTail = again.phoneTail.ifEmpty { sent.phoneTail })
                    readyAt = readyAt(sent)
                } else {
                    ui.step(context.getString(R.string.signing_in))
                    return readable(context) { api.checkCode(token, answer.filter { it.isDigit() }) }
                }
            } catch (e: IllegalStateException) {
                // A wrong code, or Glovo will not send yet: say so and ask again.
                problem = e.message
            }
        }
    }

    private fun readyAt(sent: GlovoApi.CodeSent): Long = System.currentTimeMillis() + sent.waitSeconds * 1000L

    /** Runs a call and turns its failure into a sentence the person can read. */
    private fun <T> readable(context: Context, block: () -> T): T = try {
        block()
    } catch (_: GlovoApi.Blocked) {
        throw IllegalStateException(context.getString(R.string.glovo_blocked))
    } catch (e: GlovoApi.HttpError) {
        throw IllegalStateException(context.getString(R.string.glovo_error, e.code, e.glovoMessage))
    }

    override fun connect(context: Context, account: Account, sink: Sink): Connection =
        GlovoConnection(context.applicationContext, account, sink)
}
