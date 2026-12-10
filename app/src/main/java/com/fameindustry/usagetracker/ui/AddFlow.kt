package com.fameindustry.usagetracker.ui

import com.fameindustry.usagetracker.R
import com.fameindustry.usagetracker.str
import android.annotation.SuppressLint
import android.content.Intent
import android.net.Uri
import android.webkit.CookieManager
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import kotlinx.coroutines.delay
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.fameindustry.usagetracker.data.Accounts
import com.fameindustry.usagetracker.data.Brand
import com.fameindustry.usagetracker.data.ProviderKind
import com.fameindustry.usagetracker.data.kinds
import com.fameindustry.usagetracker.net.Claude
import com.fameindustry.usagetracker.net.Google
import com.fameindustry.usagetracker.net.LoginResult
import com.fameindustry.usagetracker.net.OpenAi
import com.fameindustry.usagetracker.net.Pkce
import com.fameindustry.usagetracker.net.friendlyError
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.withResumed
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.net.BindException

/** "+" sheet: pick a brand, then (for brands with split limits) chat vs agent. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddSheet(onDismiss: () -> Unit, onPick: (ProviderKind) -> Unit) {
    var brand by remember { mutableStateOf<Brand?>(null) }
    BackHandler(enabled = brand != null) { brand = null }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        // Forward goes left, back goes right; the sheet height animates with the content.
        AnimatedContent(
            targetState = brand,
            transitionSpec = {
                val dir = if (targetState != null) 1 else -1
                (slideInHorizontally(tween(300)) { it * dir / 2 } + fadeIn(tween(300))) togetherWith
                    (slideOutHorizontally(tween(250)) { -it * dir / 2 } + fadeOut(tween(200))) using
                    SizeTransform(clip = false)
            },
            label = "addStep",
        ) { b ->
            Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(bottom = 32.dp)) {
                if (b == null) {
                    Text(str(R.string.add_what), style = MaterialTheme.typography.titleLarge)
                    Spacer(Modifier.height(24.dp))
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                        Brand.entries.forEachIndexed { i, br ->
                            PopIn(delayMs = 60 * i) {
                                Column(
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    modifier = Modifier.clip(RoundedCornerShape(16.dp)).clickable {
                                        val kinds = br.kinds()
                                        if (kinds.size == 1) onPick(kinds.first()) else brand = br
                                    }.padding(8.dp),
                                ) {
                                    BrandBadge(br, size = 64)
                                    Spacer(Modifier.height(8.dp))
                                    Text(br.title, style = MaterialTheme.typography.labelLarge)
                                }
                            }
                        }
                    }
                } else {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconButton(onClick = { brand = null }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, str(R.string.back)) }
                        Text(str(R.string.add_separate, b.title), style = MaterialTheme.typography.titleLarge)
                    }
                    Spacer(Modifier.height(12.dp))
                    b.kinds().forEachIndexed { i, kind ->
                        PopIn(delayMs = 70 * i) {
                            Card(Modifier.fillMaxWidth().padding(vertical = 6.dp).clickable { onPick(kind) }) {
                                Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                                    ProviderIcon(kind, 40)
                                    Hspace(14)
                                    Column(Modifier.weight(1f)) {
                                        Text(kind.title, style = MaterialTheme.typography.titleMedium)
                                        Text(str(kind.subtitle), style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                    Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** Scales and fades its content in with a springy overshoot, after [delayMs]. */
@Composable
fun PopIn(delayMs: Int = 0, content: @Composable () -> Unit) {
    val p = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        delay(delayMs.toLong())
        p.animateTo(1f, spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessLow))
    }
    Box(Modifier.graphicsLayer {
        val v = p.value
        scaleX = 0.6f + 0.4f * v
        scaleY = 0.6f + 0.4f * v
        alpha = v.coerceIn(0f, 1f)
    }) { content() }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ConnectScreen(kind: ProviderKind, onClose: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var name by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf<Job?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var webLogin by remember { mutableStateOf(false) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val awaitForeground: suspend () -> Unit = { lifecycle.withResumed {} }

    fun openBrowser(url: String) {
        ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    fun run(block: suspend () -> LoginResult) {
        error = null
        busy = scope.launch {
            try {
                Accounts.add(kind, name, block())
                onClose()
            } catch (e: BindException) {
                error = str(R.string.err_port_busy)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                error = friendlyError(e)
            } finally {
                busy = null
            }
        }
    }

    if (webLogin) {
        ClaudeWebLogin(
            onBack = { webLogin = false },
            onSessionKey = { key -> webLogin = false; run { Claude.sessionLogin(key) } },
        )
        return
    }

    BackHandler { busy?.cancel(); onClose() }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(str(R.string.connect_x, kind.title)) },
                navigationIcon = {
                    IconButton(onClick = { busy?.cancel(); onClose() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, str(R.string.back)) }
                },
            )
        },
    ) { pad ->
        Column(
            Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp).navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                ProviderIcon(kind, 48)
                Hspace(12)
                Text(str(kind.subtitle), style = MaterialTheme.typography.bodyMedium)
            }
            OutlinedTextField(
                name, { name = it }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                label = { Text(str(R.string.block_name_opt)) },
                placeholder = { Text(str(R.string.block_name_ph)) },
            )

            if (busy != null) {
                Card(Modifier.fillMaxWidth()) {
                    Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 3.dp)
                        Hspace(16)
                        Text(str(R.string.waiting_browser), Modifier.weight(1f))
                    }
                    TextButton(onClick = { busy?.cancel() }, modifier = Modifier.align(Alignment.End)) { Text(str(R.string.cancel)) }
                }
            }

            when (kind) {
                ProviderKind.CLAUDE -> ClaudeOptions(
                    enabled = busy == null,
                    onOpenBrowser = ::openBrowser,
                    onCode = { code, pkce -> run { Claude.exchangeCode(code, pkce) } },
                    onWebLogin = { webLogin = true },
                )
                ProviderKind.CODEX, ProviderKind.CHATGPT -> {
                    Text(str(R.string.openai_hint), style = MaterialTheme.typography.bodyMedium)
                    Button(enabled = busy == null, modifier = Modifier.fillMaxWidth(),
                        onClick = { run { OpenAi.login(::openBrowser, awaitForeground) } }) { Text(str(R.string.sign_in_browser)) }
                }
                ProviderKind.GEMINI_CHAT, ProviderKind.GEMINI, ProviderKind.ANTIGRAVITY -> {
                    Text(
                        when (kind) {
                            ProviderKind.GEMINI_CHAT -> str(R.string.gemini_chat_hint)
                            ProviderKind.ANTIGRAVITY -> str(R.string.antigravity_hint)
                            else -> str(R.string.gemini_hint)
                        },
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Button(enabled = busy == null, modifier = Modifier.fillMaxWidth(),
                        onClick = { run { Google.login(::openBrowser, awaitForeground) } }) { Text(str(R.string.sign_in_google)) }
                }
            }

            error?.let {
                Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
            }
            Text(
                str(R.string.creds_local),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun ClaudeOptions(
    enabled: Boolean,
    onOpenBrowser: (String) -> Unit,
    onCode: (String, Pkce) -> Unit,
    onWebLogin: () -> Unit,
) {
    val pkce = remember { Pkce() }
    var opened by remember { mutableStateOf(false) }
    var code by remember { mutableStateOf("") }

    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(str(R.string.claude_way1), style = MaterialTheme.typography.titleSmall)
            Text(str(R.string.claude_way1_hint),
                style = MaterialTheme.typography.bodySmall)
            Button(enabled = enabled, modifier = Modifier.fillMaxWidth(),
                onClick = { opened = true; onOpenBrowser(Claude.authorizeUrl(pkce)) }) { Text(str(R.string.claude_open)) }
            if (opened) {
                OutlinedTextField(code, { code = it }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                    label = { Text(str(R.string.claude_code)) })
                Button(enabled = enabled && code.isNotBlank(), modifier = Modifier.fillMaxWidth(),
                    onClick = { onCode(code, pkce) }) { Text(str(R.string.connect)) }
            }
        }
    }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(str(R.string.claude_way2), style = MaterialTheme.typography.titleSmall)
            Text(str(R.string.claude_way2_hint),
                style = MaterialTheme.typography.bodySmall)
            OutlinedButton(enabled = enabled, modifier = Modifier.fillMaxWidth(), onClick = onWebLogin) {
                Text(str(R.string.open_claude_ai))
            }
        }
    }
}

/** claude.ai inside a WebView; as soon as the sessionKey cookie appears we take it and close. */
@OptIn(ExperimentalMaterial3Api::class)
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun ClaudeWebLogin(onBack: () -> Unit, onSessionKey: (String) -> Unit) {
    BackHandler(onBack = onBack)
    var done by remember { mutableStateOf(false) }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(str(R.string.claude_ai_title)) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, str(R.string.back)) } },
            )
        },
    ) { pad ->
        AndroidView(
            modifier = Modifier.padding(pad).fillMaxSize(),
            factory = { c ->
                val cookies = CookieManager.getInstance()
                // Start logged out so a second Claude account can be added.
                cookies.removeAllCookies(null)
                WebView(c).apply {
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    webViewClient = object : WebViewClient() {
                        override fun onPageFinished(view: WebView, url: String) {
                            if (done) return
                            val key = cookies.getCookie("https://claude.ai")
                                ?.split(";")?.map { it.trim() }
                                ?.firstOrNull { it.startsWith("sessionKey=") }
                                ?.removePrefix("sessionKey=")
                            if (!key.isNullOrBlank()) {
                                done = true
                                cookies.removeAllCookies(null)
                                onSessionKey(key)
                            }
                        }
                    }
                    loadUrl("https://claude.ai/login")
                }
            },
        )
    }
}
