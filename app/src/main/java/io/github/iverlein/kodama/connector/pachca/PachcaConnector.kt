package io.github.iverlein.kodama.connector.pachca

import android.content.Context
import android.os.Build
import io.github.iverlein.kodama.R
import io.github.iverlein.kodama.core.Account
import io.github.iverlein.kodama.core.Connection
import io.github.iverlein.kodama.core.Connector
import io.github.iverlein.kodama.core.NewAccount
import io.github.iverlein.kodama.core.Question
import io.github.iverlein.kodama.core.SignInUi
import io.github.iverlein.kodama.core.Sink
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.time.Instant

/**
 * Pachca (pachca.com), the Russian work messenger. Its app pushes only through
 * Google or RuStore; Kodama signs in as a device of its own through Pachca's
 * QR device login and listens to the same realtime socket the app uses while open.
 */
object PachcaConnector : Connector {
    override val id = "pachca"
    override val name = "Pachca"
    override val appPackage = "com.pachca.app"

    override suspend fun signIn(context: Context, ui: SignInUi): NewAccount =
        withContext(Dispatchers.IO) {
            val input = ui.ask(
                Question(
                    title = context.getString(R.string.pachca_scan_title),
                    hint = context.getString(R.string.pachca_sign_in_hint),
                    kind = Question.Kind.QR,
                ),
            )
            val code = PachcaApi.codeFromQr(input)
                ?: throw IllegalArgumentException(context.getString(R.string.pachca_not_a_qr))
            val api = PachcaApi()
            val device = context.getString(R.string.pachca_device_name, Build.MODEL)
            val claim = api.claimQr(code, device)
            ui.step(context.getString(R.string.pachca_confirm, claim.digits))
            val deadline = runCatching { Instant.parse(claim.expiresAt).toEpochMilli() }
                .getOrDefault(System.currentTimeMillis() + 120_000) + 5_000
            var interval = claim.intervalSec.coerceIn(1, 10)
            while (true) {
                if (System.currentTimeMillis() > deadline) throw IllegalStateException(context.getString(R.string.pachca_expired))
                delay(interval * 1000L)
                when (val poll = api.pollQrToken(claim.claimToken)) {
                    is PachcaApi.TokenPoll.Waiting -> interval = poll.intervalSec.coerceIn(1, 10)
                    is PachcaApi.TokenPoll.Done -> {
                        val profile = PachcaApi(poll.jwt).profile()
                        val extras = JSONObject()
                            .put("account_id", poll.accountId)
                            .put("profile_id", profile.id)
                            .put("nickname", profile.nickname)
                            .put(PachcaConnection.LAST_ALIVE, System.currentTimeMillis())
                        val label = if (profile.nickname.isNotBlank()) "@" + profile.nickname else profile.id.toString()
                        return@withContext NewAccount(label, poll.jwt, extras)
                    }
                }
            }
            @Suppress("UNREACHABLE_CODE")
            error("unreachable")
        }

    override fun connect(context: Context, account: Account, sink: Sink): Connection =
        PachcaConnection(context.applicationContext, account, sink)
}
