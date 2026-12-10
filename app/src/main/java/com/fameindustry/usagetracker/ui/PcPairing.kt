package com.fameindustry.usagetracker.ui

import com.fameindustry.usagetracker.R
import com.fameindustry.usagetracker.str
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Computer
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.QrCodeScanner
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.fameindustry.usagetracker.data.PairedPc
import com.fameindustry.usagetracker.net.AppScope
import com.fameindustry.usagetracker.net.PcSync
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning
import kotlinx.coroutines.launch
import java.io.File

private const val SCRIPT = "usagetraker-sync"
private const val SCRIPT_WIN = "usagetraker-sync.exe"
private const val INSTALL_LINUX = "chmod +x $SCRIPT && ./$SCRIPT --install"
private const val INSTALL_WIN = ".\\$SCRIPT_WIN --install"

/** Settings card: paired computers plus the "connect a computer" flow. */
@Composable
fun PcSection(pcs: List<PairedPc>) {
    var pairing by remember { mutableStateOf(false) }
    var removing by remember { mutableStateOf<PairedPc?>(null) }
    val now by rememberNow()
    // Fresh numbers (and cleared errors) whenever the section is shown; one small request per PC.
    LaunchedEffect(Unit) { PcSync.refreshAll() }

    Section(str(R.string.pc_title), "pc") {
        Column {
            Text(
                str(R.string.pc_desc),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            pcs.forEach { pc ->
                ListItem(
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    leadingContent = { Icon(Icons.Outlined.Computer, null) },
                    headlineContent = { Text(pc.summary?.host ?: str(R.string.computer)) },
                    supportingContent = {
                        Text(
                            pc.error ?: pc.summary?.let { str(R.string.updated_ago, ago(it.at, now)) } ?: str(R.string.pc_waiting),
                            color = if (pc.error != null) MaterialTheme.colorScheme.error else Color.Unspecified,
                        )
                    },
                    trailingContent = { IconButton(onClick = { removing = pc }) { Icon(Icons.Outlined.Delete, str(R.string.disconnect)) } },
                )
            }
            Button(onClick = { pairing = true }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp)) {
                Text(str(R.string.pc_connect))
            }
        }
    }

    if (pairing) PairDialog(onDone = { pairing = false })
    removing?.let { pc ->
        AlertDialog(
            onDismissRequest = { removing = null },
            title = { Text(str(R.string.pc_disconnect_q, pc.summary?.host ?: str(R.string.computer))) },
            text = { Text(str(R.string.pc_disconnect_body, SCRIPT)) },
            confirmButton = { TextButton(onClick = { PcSync.remove(pc.id); removing = null }) { Text(str(R.string.disconnect)) } },
            dismissButton = { TextButton(onClick = { removing = null }) { Text(str(R.string.cancel)) } },
        )
    }
}

@Composable
private fun PairDialog(onDone: () -> Unit) {
    val ctx = LocalContext.current
    val clipboard = LocalClipboardManager.current
    var code by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }

    fun connect(text: String) {
        PcSync.parsePairing(text).fold(
            onSuccess = { pc ->
                if (!PcSync.add(pc)) {
                    error = str(R.string.pc_already)
                } else {
                    // App scope: the dialog closes right away, which would cancel its own scope.
                    AppScope.launch { PcSync.refresh(pc.id) }
                    Toast.makeText(ctx, str(R.string.pc_connected), Toast.LENGTH_SHORT).show()
                    onDone()
                }
            },
            onFailure = { error = it.message },
        )
    }

    var os by remember { mutableStateOf("linux") }
    AlertDialog(
        onDismissRequest = onDone,
        title = { Text(str(R.string.pc_connect)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Step("1", str(R.string.pc_step1))
                // One build per system: the Linux binary and the Windows .exe ship inside the app.
                OutlinedButton(onClick = { os = "linux"; shareScript(ctx, SCRIPT) }, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Outlined.Share, null); Hspace(8); Text(str(R.string.pc_send_for, "Linux"))
                }
                OutlinedButton(onClick = { os = "windows"; shareScript(ctx, SCRIPT_WIN) }, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Outlined.Share, null); Hspace(8); Text(str(R.string.pc_send_for, "Windows"))
                }
                Step("2", str(R.string.pc_step2) + " (" + (if (os == "windows") "Windows" else "Linux") + ")")
                Row(
                    Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(8.dp))
                        .padding(start = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val installCmd = if (os == "windows") INSTALL_WIN else INSTALL_LINUX
                    Text(installCmd, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.weight(1f))
                    IconButton(onClick = {
                        clipboard.setText(AnnotatedString(installCmd))
                        Toast.makeText(ctx, str(R.string.copied), Toast.LENGTH_SHORT).show()
                    }) { Icon(Icons.Outlined.ContentCopy, str(R.string.copy)) }
                }
                Step("3", str(R.string.pc_step3))
                Button(onClick = {
                    error = null
                    // The scanner is a Google Play services feature. Phones without them (for example
                    // GrapheneOS) must get a hint instead of a crash: use the camera app or paste the code.
                    val gms = runCatching { GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(ctx) }
                        .getOrDefault(ConnectionResult.SERVICE_MISSING)
                    if (gms != ConnectionResult.SUCCESS) {
                        error = str(R.string.pc_scanner_no_gms)
                    } else {
                        try {
                            val options = GmsBarcodeScannerOptions.Builder().setBarcodeFormats(Barcode.FORMAT_QR_CODE).build()
                            GmsBarcodeScanning.getClient(ctx, options).startScan()
                                .addOnSuccessListener { b -> connect(b.rawValue.orEmpty()) }
                                .addOnFailureListener { e -> error = str(R.string.pc_scanner_err, e.message.orEmpty()) }
                        } catch (t: Throwable) {
                            error = str(R.string.pc_scanner_err, t.message.orEmpty())
                        }
                    }
                }, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Outlined.QrCodeScanner, null); Hspace(8); Text(str(R.string.pc_scan))
                }
                OutlinedTextField(
                    code, { code = it; error = null }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                    label = { Text(str(R.string.pc_paste)) },
                )
                error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            }
        },
        confirmButton = { TextButton(enabled = code.isNotBlank(), onClick = { connect(code) }) { Text(str(R.string.connect)) } },
        dismissButton = { TextButton(onClick = onDone) { Text(str(R.string.close)) } },
    )
}

@Composable
private fun Step(n: String, text: String) {
    Row {
        Text("$n. ", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
        Text(text, style = MaterialTheme.typography.bodyMedium)
    }
}

/** The companion script ships inside the app; hand it to any share target as a file. */
private fun shareScript(ctx: Context, name: String) {
    val dir = File(ctx.cacheDir, "shared").apply { mkdirs() }
    val file = File(dir, name)
    ctx.assets.open(name).use { input -> file.outputStream().use { input.copyTo(it) } }
    val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", file)
    val send = Intent(Intent.ACTION_SEND)
        .setType("application/octet-stream")
        .putExtra(Intent.EXTRA_STREAM, uri)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    ctx.startActivity(Intent.createChooser(send, str(R.string.pc_share_title)))
}
