package io.github.iverlein.kodama.core

import android.content.Context
import org.json.JSONObject

/** Debug builds only: a connector that asks for an SMS code and signs nothing in. */
object ExtraConnectors {
    val list: List<Connector> = listOf(
        object : Connector {
            override val id = "debug-sms"
            override val name = "Debug: SMS code"
            override val appPackage: String? = null

            override suspend fun signIn(context: Context, ui: SignInUi): NewAccount {
                val code = ui.ask(Question(title = "Code from the SMS", kind = Question.Kind.CODE))
                android.util.Log.i("KodamaDebug", "sms code answered: " + code)
                throw IllegalStateException("debug: got " + code)
            }

            override fun connect(context: Context, account: Account, sink: Sink): Connection = error("debug")
        },
    )
}
