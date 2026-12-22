package io.github.iverlein.kodama.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import io.github.iverlein.kodama.R
import io.github.iverlein.kodama.core.Account
import io.github.iverlein.kodama.core.AccountStore
import io.github.iverlein.kodama.core.Bridge
import io.github.iverlein.kodama.core.BridgeService
import io.github.iverlein.kodama.core.Connector
import io.github.iverlein.kodama.core.Connectors
import io.github.iverlein.kodama.core.LinkState
import io.github.iverlein.kodama.core.Notifier
import io.github.iverlein.kodama.core.Captcha
import io.github.iverlein.kodama.core.CaptchaBroker
import io.github.iverlein.kodama.core.CodeListener
import io.github.iverlein.kodama.core.Question
import io.github.iverlein.kodama.core.SignInUi
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        AccountStore.load(this)
        Notifier.ensureBaseChannels(this)
        if (AccountStore.accounts.value.isNotEmpty()) BridgeService.sync(this)
        setContent { KodamaTheme { Surface(Modifier.fillMaxSize()) { App() } } }
    }
}

@Composable
private fun KodamaTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val ctx = LocalContext.current
    val scheme = if (dark) dynamicDarkColorScheme(ctx) else dynamicLightColorScheme(ctx)
    MaterialTheme(colorScheme = scheme, content = content)
}

@Composable
private fun App() {
    var adding by remember { mutableStateOf<Connector?>(null) }
    var choosing by remember { mutableStateOf(false) }
    val current = adding
    when {
        current != null -> SignInScreen(current, onDone = { adding = null })
        choosing -> ChooseScreen(onPick = { adding = it; choosing = false }, onBack = { choosing = false })
        else -> HomeScreen(onAdd = {
            if (Connectors.all.size == 1) adding = Connectors.all.first() else choosing = true
        })
    }
}

@Composable
private fun Screen(content: @Composable () -> Unit) {
    Column(
        Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) { content() }
}

@Composable
private fun HomeScreen(onAdd: () -> Unit) {
    val ctx = LocalContext.current
    val accounts by AccountStore.accounts.collectAsState()
    val status by Bridge.status.collectAsState()
    var notificationsOk by remember { mutableStateOf(true) }
    var batteryOk by remember { mutableStateOf(true) }
    var refresh by remember { mutableIntStateOf(0) }
    val lifecycle = LocalLifecycleOwner.current
    LaunchedEffect(refresh) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            notificationsOk = ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
            batteryOk = ctx.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(ctx.packageName)
        }
    }
    val askNotifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { refresh++ }
    var removing by remember { mutableStateOf<Account?>(null) }

    Screen {
        Text(stringResource(R.string.app_name), style = MaterialTheme.typography.headlineMedium)
        Text(stringResource(R.string.intro), style = MaterialTheme.typography.bodyMedium)

        if (!notificationsOk || !batteryOk) {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (!notificationsOk) {
                        Text(stringResource(R.string.need_notifications))
                        Button(onClick = { askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS) }) {
                            Text(stringResource(R.string.allow))
                        }
                    }
                    if (!batteryOk) {
                        Text(stringResource(R.string.need_battery))
                        Button(onClick = {
                            ctx.startActivity(
                                Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:" + ctx.packageName)),
                            )
                        }) { Text(stringResource(R.string.allow)) }
                    }
                }
            }
        }

        if (accounts.isEmpty()) Text(stringResource(R.string.no_accounts), style = MaterialTheme.typography.bodyLarge)
        accounts.forEach { a ->
            val connector = Connectors.byId(a.connectorId)
            val s = status[a.id]
            Card(Modifier.fillMaxWidth()) {
                Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("${connector?.name ?: a.connectorId} · ${a.label}", style = MaterialTheme.typography.titleMedium)
                        Text(stateText(s?.state), style = MaterialTheme.typography.bodyMedium)
                        if (s?.detail != null && s.state != LinkState.CONNECTED) {
                            Text(s.detail, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    TextButton(onClick = { removing = a }) { Text(stringResource(R.string.remove)) }
                }
            }
        }
        Button(onClick = onAdd) { Text(stringResource(R.string.add_account)) }
    }

    removing?.let { a ->
        AlertDialog(
            onDismissRequest = { removing = null },
            title = { Text(stringResource(R.string.remove_title, a.label)) },
            text = { Text(stringResource(R.string.remove_text)) },
            confirmButton = {
                TextButton(onClick = {
                    Notifier.removeAccount(ctx, a)
                    AccountStore.remove(ctx, a.id)
                    BridgeService.sync(ctx)
                    removing = null
                }) { Text(stringResource(R.string.remove)) }
            },
            dismissButton = { TextButton(onClick = { removing = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

@Composable
private fun stateText(state: LinkState?): String = stringResource(
    when (state) {
        LinkState.CONNECTED -> R.string.state_connected
        LinkState.WAITING -> R.string.state_waiting
        LinkState.SIGNED_OUT -> R.string.state_signed_out
        else -> R.string.state_connecting
    },
)

@Composable
private fun ChooseScreen(onPick: (Connector) -> Unit, onBack: () -> Unit) {
    BackHandler(onBack = onBack)
    Screen {
        Text(stringResource(R.string.choose_service), style = MaterialTheme.typography.headlineSmall)
        Connectors.all.forEach { c -> OutlinedButton(onClick = { onPick(c) }, Modifier.fillMaxWidth()) { Text(c.name) } }
    }
}

@Composable
private fun SignInScreen(connector: Connector, onDone: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var question by remember { mutableStateOf<Question?>(null) }
    var answer by remember { mutableStateOf<CompletableDeferred<String>?>(null) }
    var input by remember { mutableStateOf("") }
    var step by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var job by remember { mutableStateOf<Job?>(null) }

    fun cancel() {
        job?.cancel()
        onDone()
    }
    BackHandler(onBack = ::cancel)

    fun reply(text: String) {
        val a = answer ?: return
        if (text.isBlank()) return
        answer = null
        question = null
        a.complete(text.trim())
    }

    val ui = remember {
        object : SignInUi {
            override fun step(text: String?) {
                step = text
            }

            override suspend fun ask(question: Question): String = withContext(Dispatchers.Main) {
                val d = CompletableDeferred<String>()
                input = question.initial
                answer = d
                show(question)
                d.await()
            }

            override suspend fun captcha(challenge: Captcha): String? =
                CaptchaBroker.solveNow(ctx, ctx.getString(R.string.captcha_title, connector.name), challenge)

            private fun show(q: Question) {
                error = null
                question = q
            }
        }
    }

    fun start() {
        error = null
        step = null
        job = scope.launch {
            try {
                val new = withContext(Dispatchers.IO) { connector.signIn(ctx, ui) }
                val account = AccountStore.add(ctx, connector.id, new)
                Notifier.ensureAccountChannel(ctx, account)
                BridgeService.sync(ctx)
                onDone()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                question = null
                answer = null
                error = e.message ?: e.javaClass.simpleName
            } finally {
                step = null
            }
        }
    }
    LaunchedEffect(connector.id) { start() }

    val scan = rememberLauncherForActivityResult(ScanContract()) { r -> r.contents?.let { input = it; reply(it) } }
    val q = question

    // A code is read from the SMS app's notification, once the person lets Kodama read notifications.
    var listenerOk by remember { mutableStateOf(CodeListener.granted(ctx)) }
    val lifecycleOwner = LocalLifecycleOwner.current
    if (q?.kind == Question.Kind.CODE) {
        LaunchedEffect(q) {
            lifecycleOwner.repeatOnLifecycle(Lifecycle.State.RESUMED) { listenerOk = CodeListener.granted(ctx) }
        }
        DisposableEffect(q) {
            CodeListener.waiting = true
            onDispose { CodeListener.waiting = false }
        }
        LaunchedEffect(q) {
            CodeListener.found.collect { code ->
                input = code
                reply(code)
            }
        }
    }

    Screen {
        Text(stringResource(R.string.sign_in_to, connector.name), style = MaterialTheme.typography.headlineSmall)
        if (q != null) {
            Text(q.title, style = MaterialTheme.typography.titleMedium)
            if (q.hint.isNotBlank()) Text(q.hint, style = MaterialTheme.typography.bodyMedium)
            when (q.kind) {
                Question.Kind.CHOICE -> q.choices.forEach { c ->
                    val chosen = c.value == input
                    if (chosen) {
                        Button(onClick = { reply(c.value) }, Modifier.fillMaxWidth()) { Text(c.label) }
                    } else {
                        OutlinedButton(onClick = { reply(c.value) }, Modifier.fillMaxWidth()) { Text(c.label) }
                    }
                }
                else -> {
                    if (q.kind == Question.Kind.QR) {
                        Button(onClick = {
                            scan.launch(
                                ScanOptions()
                                    .setDesiredBarcodeFormats(ScanOptions.QR_CODE)
                                    .setBeepEnabled(false)
                                    .setOrientationLocked(false)
                                    .setPrompt(ctx.getString(R.string.scan_prompt)),
                            )
                        }) { Text(stringResource(R.string.scan_qr)) }
                    }
                    if (q.kind == Question.Kind.CODE) {
                        if (listenerOk) {
                            Text(stringResource(R.string.sms_waiting), style = MaterialTheme.typography.bodySmall)
                        } else {
                            Text(stringResource(R.string.sms_read_hint), style = MaterialTheme.typography.bodySmall)
                            OutlinedButton(onClick = {
                                ctx.startActivity(
                                    Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
                                        .putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME, CodeListener.component(ctx).flattenToString()),
                                )
                            }) { Text(stringResource(R.string.sms_read_allow)) }
                        }
                    }
                    OutlinedTextField(
                        value = input,
                        onValueChange = { input = it },
                        label = { Text(stringResource(if (q.kind == Question.Kind.QR) R.string.paste_link else R.string.answer)) },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(
                            keyboardType = when (q.kind) {
                                Question.Kind.PHONE -> KeyboardType.Phone
                                Question.Kind.CODE -> KeyboardType.NumberPassword
                                Question.Kind.EMAIL -> KeyboardType.Email
                                Question.Kind.PASSWORD -> KeyboardType.Password
                                else -> KeyboardType.Text
                            },
                        ),
                        visualTransformation = if (q.kind == Question.Kind.PASSWORD) PasswordVisualTransformation() else VisualTransformation.None,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Button(enabled = input.isNotBlank(), onClick = { reply(input) }) { Text(stringResource(R.string.next)) }
                    // Other answers beside the typed one, such as sending the code another way.
                    var now by remember(q) { mutableStateOf(System.currentTimeMillis()) }
                    LaunchedEffect(q) {
                        while (q.choices.any { it.notBeforeMillis > now }) {
                            delay(500)
                            now = System.currentTimeMillis()
                        }
                    }
                    q.choices.forEach { c ->
                        val wait = (c.notBeforeMillis - now + 999) / 1000
                        OutlinedButton(enabled = wait <= 0, onClick = { reply(c.value) }, modifier = Modifier.fillMaxWidth()) {
                            Text(if (wait > 0) stringResource(R.string.choice_in_seconds, c.label, wait) else c.label)
                        }
                    }
                }
            }
        } else if (job?.isActive == true) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                CircularProgressIndicator()
                Text(step ?: stringResource(R.string.signing_in), style = MaterialTheme.typography.titleMedium)
            }
        }
        error?.let {
            Text(it, color = MaterialTheme.colorScheme.error)
            Button(onClick = ::start) { Text(stringResource(R.string.try_again)) }
        }
        TextButton(onClick = ::cancel) { Text(stringResource(R.string.cancel)) }
        Spacer(Modifier.height(8.dp))
    }
}
