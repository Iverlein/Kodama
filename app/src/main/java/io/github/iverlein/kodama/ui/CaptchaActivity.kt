package io.github.iverlein.kodama.ui

import android.annotation.SuppressLint
import android.net.Uri
import android.os.Bundle
import android.view.ViewGroup
import android.webkit.JavascriptInterface
import android.webkit.WebView
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import io.github.iverlein.kodama.core.Captcha
import io.github.iverlein.kodama.core.CaptchaBroker
import org.json.JSONObject

/**
 * Shows a service's captcha in a WebView, the way its own app does, and hands
 * the token back through [CaptchaBroker]. Leaving the screen gives up.
 */
class CaptchaActivity : ComponentActivity() {
    private var id = 0
    private var done = false

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        id = intent.getIntExtra(EXTRA_ID, 0)
        val request = CaptchaBroker.get(id)
        if (request == null) {
            finish()
            return
        }
        title = request.title
        val web = WebView(this)
        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        web.addJavascriptInterface(Bridge(), "Kodama")
        ViewCompat.setOnApplyWindowInsetsListener(web) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        setContentView(web, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        web.loadDataWithBaseURL(request.challenge.pageUrl, page(request.challenge), "text/html", "utf-8", null)
    }

    override fun onDestroy() {
        if (!done && !isChangingConfigurations) CaptchaBroker.finish(id, null)
        super.onDestroy()
    }

    private inner class Bridge {
        @JavascriptInterface
        fun onToken(token: String) {
            runOnUiThread {
                done = true
                CaptchaBroker.finish(id, token)
                finish()
            }
        }
    }

    companion object {
        const val EXTRA_ID = "captcha_id"

        /** The widget alone on a page, its token sent to Kodama.onToken. */
        fun page(c: Captcha): String {
            val key = JSONObject.quote(c.siteKey)
            val lang = JSONObject.quote(c.language)
            val (script, render) = when (c.provider) {
                Captcha.Provider.HCAPTCHA ->
                    // The host is what hCaptcha's own Android SDK claims: without one it answers invalid-data.
                    "https://js.hcaptcha.com/1/api.js?render=explicit&onload=kodamaLoad&recaptchacompat=off" +
                        "&hl=" + Uri.encode(c.language) + "&host=" + Uri.encode(c.siteKey + ".android-sdk.hcaptcha.com") to
                        "hcaptcha.render('box', {sitekey: $key, hl: $lang, callback: function (t) { Kodama.onToken(t); }});"
                Captcha.Provider.YANDEX ->
                    "https://smartcaptcha.cloud.yandex.ru/captcha.js?render=onload&onload=kodamaLoad" to
                        "window.smartCaptcha.render(document.getElementById('box'), {sitekey: $key, hl: $lang, callback: function (t) { Kodama.onToken(t); }});"
            }
            return """
                <!doctype html><html><head>
                <meta name="viewport" content="width=device-width, initial-scale=1.0">
                <style>html,body{height:100%;margin:0}body{display:flex;align-items:center;justify-content:center}</style>
                <script>function kodamaLoad() { $render }</script>
                <script src="$script" async defer></script>
                </head><body><div id="box"></div></body></html>
            """.trimIndent()
        }
    }
}
