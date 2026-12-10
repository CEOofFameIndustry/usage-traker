package com.fameindustry.usagetracker.ui

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.fameindustry.usagetracker.R
import com.fameindustry.usagetracker.appLocale
import com.fameindustry.usagetracker.data.AppState
import com.fameindustry.usagetracker.net.Tips
import com.fameindustry.usagetracker.str

/** Where bug reports go; also the contact in the privacy policy. */
const val SUPPORT_EMAIL = "2secondary2surfaced@protonmail.com"

private fun Context.activity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.activity()
    else -> null
}

/**
 * Opens the mail app with a report addressed to [SUPPORT_EMAIL]. Adds only what helps with a bug:
 * versions, device, language, which kinds of blocks exist and their current error texts. No names,
 * e-mail addresses or tokens. The user sees and edits everything before sending.
 */
fun reportProblem(ctx: Context, state: AppState) {
    val info = runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0) }.getOrNull()
    val errors = state.accounts.mapNotNull { a -> a.snapshot?.error?.let { "${a.kind.name}: $it" } } +
        state.pcs.mapNotNull { pc -> pc.error?.let { "PC: $it" } }
    val body = buildString {
        appendLine(str(R.string.bug_describe))
        appendLine(); appendLine(); appendLine()
        appendLine("———")
        appendLine("Usage Traker ${info?.versionName} (${info?.longVersionCode})")
        appendLine("Android ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT}) · ${Build.MANUFACTURER} ${Build.MODEL}")
        appendLine("Language: ${appLocale().toLanguageTag()}")
        appendLine("Blocks: ${state.accounts.joinToString { it.kind.name }.ifEmpty { "—" }} · PCs: ${state.pcs.size}")
        if (errors.isNotEmpty()) {
            appendLine("Errors:")
            errors.forEach { appendLine("• ${it.take(300)}") }
        }
    }
    val mail = Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:"))
        .putExtra(Intent.EXTRA_EMAIL, arrayOf(SUPPORT_EMAIL))
        .putExtra(Intent.EXTRA_SUBJECT, "Usage Traker — problem report")
        .putExtra(Intent.EXTRA_TEXT, body)
    try {
        ctx.startActivity(mail)
    } catch (_: ActivityNotFoundException) {
        ctx.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("e-mail", SUPPORT_EMAIL))
        Toast.makeText(ctx, str(R.string.no_email_app, SUPPORT_EMAIL), Toast.LENGTH_LONG).show()
    }
}

@Composable
fun SupportDialog(onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val state by Tips.state.collectAsState()
    LaunchedEffect(Unit) { Tips.connect(ctx) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(str(R.string.support)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(str(R.string.support_body), style = MaterialTheme.typography.bodyMedium)
                when (val s = state) {
                    Tips.State.Loading -> Box(Modifier.fillMaxWidth().padding(8.dp), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator()
                    }
                    Tips.State.Unavailable -> Text(
                        str(R.string.tips_unavailable),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    is Tips.State.Ready -> s.products.forEach { p ->
                        val label = when (p.productId) {
                            "tip_small" -> str(R.string.tip_small)
                            "tip_medium" -> str(R.string.tip_medium)
                            "tip_large" -> str(R.string.tip_large)
                            else -> p.name
                        }
                        OutlinedButton(
                            onClick = { ctx.activity()?.let { Tips.buy(it, p) } },
                            modifier = Modifier.fillMaxWidth(),
                        ) { Text("$label · ${Tips.price(p)}") }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(str(R.string.close)) } },
    )
}

/** The privacy policy bundled with the app (works offline), in Ukrainian or English. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PrivacyDialog(onDismiss: () -> Unit) {
    val page = if (appLocale().language == "uk") "privacy-policy-uk.html" else "privacy-policy.html"
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Scaffold(
            topBar = {
                TopAppBar(
                    title = { Text(str(R.string.privacy)) },
                    navigationIcon = {
                        IconButton(onClick = onDismiss) { Icon(Icons.AutoMirrored.Filled.ArrowBack, str(R.string.back)) }
                    },
                )
            },
        ) { pad ->
            AndroidView(
                modifier = Modifier.padding(pad).fillMaxSize(),
                factory = { c ->
                    WebView(c).apply {
                        // Static page: no JavaScript; links (mailto, provider policies) open outside.
                        settings.javaScriptEnabled = false
                        webViewClient = object : WebViewClient() {
                            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                                runCatching { c.startActivity(Intent(Intent.ACTION_VIEW, request.url)) }
                                return true
                            }
                        }
                        loadUrl("file:///android_asset/$page")
                    }
                },
            )
        }
    }
}
