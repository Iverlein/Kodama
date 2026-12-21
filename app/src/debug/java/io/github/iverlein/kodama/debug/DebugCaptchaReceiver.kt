package io.github.iverlein.kodama.debug

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import io.github.iverlein.kodama.core.Account
import io.github.iverlein.kodama.core.Captcha
import io.github.iverlein.kodama.core.CaptchaBroker
import io.github.iverlein.kodama.core.Notifier
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.json.JSONObject

/** Asks for a captcha the way a background connection does; the token goes to logcat (tag KodamaDebug). */
class DebugCaptchaReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val yandex = intent.getStringExtra("provider") == "yandex"
        // hCaptcha's published test key always passes.
        val key = intent.getStringExtra("key") ?: "10000000-ffff-ffff-ffff-000000000001"
        val challenge = Captcha(
            if (yandex) Captcha.Provider.YANDEX else Captcha.Provider.HCAPTCHA,
            key,
            if (yandex) "https://dodopizza.ru" else null,
            "en",
        )
        val app = context.applicationContext
        Notifier.ensureBaseChannels(app)
        val account = Account("debug", "dodo", "debug", "", JSONObject())
        CoroutineScope(Dispatchers.Default).launch {
            val token = CaptchaBroker.solveLater(app, account, "Dodo Pizza asks for a captcha", challenge)
            Log.i("KodamaDebug", "captcha token: " + (token?.take(40) ?: "null"))
        }
    }
}
