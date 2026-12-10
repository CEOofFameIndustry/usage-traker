package com.fameindustry.usagetracker.ui

import com.fameindustry.usagetracker.R
import com.fameindustry.usagetracker.str
import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Favorite
import androidx.compose.material.icons.outlined.Info
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Row
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.graphicsLayer
import kotlinx.coroutines.flow.map
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.TextButton
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.toArgb
import com.fameindustry.usagetracker.data.ProviderKind
import com.fameindustry.usagetracker.ui.theme.COLOR_PRESETS
import com.fameindustry.usagetracker.ui.theme.DEFAULT_ACCENT
import androidx.compose.material.icons.outlined.BugReport
import androidx.compose.material.icons.outlined.PrivacyTip
import androidx.compose.runtime.LaunchedEffect
import com.fameindustry.usagetracker.net.Tips
import androidx.compose.material.icons.outlined.Language
import com.fameindustry.usagetracker.appLocale
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.fameindustry.usagetracker.data.LimitStyle
import com.fameindustry.usagetracker.data.LimitWindow
import com.fameindustry.usagetracker.data.AppState
import com.fameindustry.usagetracker.data.Settings
import com.fameindustry.usagetracker.data.Store
import com.fameindustry.usagetracker.data.ThemeMode
import com.fameindustry.usagetracker.work.Background
import com.fameindustry.usagetracker.work.Notifier
import com.fameindustry.usagetracker.work.ResetAlarms
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.material.icons.outlined.Alarm
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.LifecycleResumeEffect


@Composable
fun SettingsScreen(state: AppState) {
    val settings = state.settings
    val ctx = LocalContext.current
    // Re-check the exact-alarm permission whenever the user comes back from system settings.
    var exactAllowed by remember { mutableStateOf(ResetAlarms.canBeExact(ctx)) }
    LifecycleResumeEffect(Unit) {
        exactAllowed = ResetAlarms.canBeExact(ctx)
        onPauseOrDispose {}
    }
    fun set(t: (Settings) -> Settings) = Store.update { it.copy(settings = t(it.settings)) }
    var showSupport by remember { mutableStateOf(false) }
    var pickAccent by remember { mutableStateOf(false) }
    var editingAi by remember { mutableStateOf<ProviderKind?>(null) }
    if (pickAccent) ColorPickerDialog(
        title = str(R.string.set_accent),
        initial = settings.accent?.let { Color(it) } ?: DEFAULT_ACCENT,
        onPick = { c -> set { it.copy(accent = c.toArgb().toLong() and 0xFFFFFFFFL) } },
        onDismiss = { pickAccent = false },
        onReset = { set { it.copy(accent = null) } },
    )
    editingAi?.let { kind ->
        ColorPickerDialog(
            title = kind.title,
            initial = kind.palette().first(),
            onPick = { c -> set { it.copy(aiColors = it.aiColors + (kind.name to (c.toArgb().toLong() and 0xFFFFFFFFL))) } },
            onDismiss = { editingAi = null },
            onReset = { set { it.copy(aiColors = it.aiColors - kind.name) } },
        )
    }
    var showPrivacy by remember { mutableStateOf(false) }
    if (showSupport) SupportDialog(onDismiss = { showSupport = false })
    if (showPrivacy) PrivacyDialog(onDismiss = { showPrivacy = false })
    LaunchedEffect(Unit) {
        Tips.thanks.collect { Toast.makeText(ctx, str(R.string.tips_thanks), Toast.LENGTH_LONG).show() }
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        set { it.copy(notificationsEnabled = granted) }
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Section(str(R.string.set_theme), "theme") {
            Segmented(ThemeMode.entries, settings.theme, { str(it.title) }) { m -> set { it.copy(theme = m) } }
        }

        // Android 13+ has a per-app language screen; older versions follow the system language.
        if (Build.VERSION.SDK_INT >= 33) {
            Card(Modifier.fillMaxWidth()) {
                ListItem(
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    modifier = Modifier.clickable {
                        ctx.startActivity(
                            Intent(android.provider.Settings.ACTION_APP_LOCALE_SETTINGS, Uri.parse("package:${ctx.packageName}")),
                        )
                    },
                    leadingContent = { Icon(Icons.Outlined.Language, null) },
                    headlineContent = { Text(str(R.string.set_language)) },
                    supportingContent = { Text(appLocale().let { it.getDisplayName(it) }.replaceFirstChar { it.uppercase() }) },
                )
            }
        }

        Section(str(R.string.set_style), "style") {
            Segmented(LimitStyle.entries, settings.style, { str(it.title) }) { s -> set { it.copy(style = s) } }
            Spacer(Modifier.height(16.dp))
            val now = System.currentTimeMillis()
            LimitWindows(
                listOf(
                    LimitWindow("a", str(R.string.win_5h), 42f, now + 2 * 3_600_000 + 15 * 60_000),
                    LimitWindow("b", str(R.string.win_week), 87f, now + 3 * 86_400_000L),
                ),
                settings.style, now, kind = ProviderKind.CLAUDE,
            )
        }

        Section(str(R.string.set_accent), "accent") {
            val accent = settings.accent
            val isPreset = accent == null || COLOR_PRESETS.any { it.color == accent }
            @OptIn(ExperimentalLayoutApi::class)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                ColorSwatch(DEFAULT_ACCENT, accent == null, str(R.string.accent_default), { set { it.copy(accent = null) } })
                COLOR_PRESETS.forEach { p ->
                    ColorSwatch(Color(p.color), accent == p.color, p.name, { set { it.copy(accent = p.color) } })
                }
                ColorSwatch(if (isPreset) null else Color(accent!!), !isPreset, str(R.string.accent_custom), { pickAccent = true })
            }
        }

        Section(str(R.string.set_ai_colors), "ai_colors") {
            Text(str(R.string.set_ai_colors_sub), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            ProviderKind.entries.forEach { kind ->
                val custom = settings.aiColors[kind.name]
                ListItem(
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    modifier = Modifier.clickable { editingAi = kind },
                    leadingContent = { ProviderIcon(kind, 32) },
                    headlineContent = { Text(kind.title) },
                    supportingContent = { Text(custom?.let { Color(it).toHex() } ?: str(R.string.ai_color_brand)) },
                    trailingContent = {
                        Box(Modifier.size(width = 44.dp, height = 22.dp)
                            .background(Brush.horizontalGradient(kind.palette().let { if (it.size > 1) it else it + it }), RoundedCornerShape(11.dp)))
                    },
                )
            }
            AnimatedVisibility(settings.aiColors.isNotEmpty()) {
                TextButton(onClick = { set { it.copy(aiColors = emptyMap()) } }) { Text(str(R.string.reset_brand_colors)) }
            }
        }

        Section(str(R.string.set_notifs), "notifications") {
            SwitchRow(str(R.string.set_notifs), str(R.string.set_notifs_master_sub),
                settings.notificationsEnabled) { on ->
                if (on && Build.VERSION.SDK_INT >= 33 && !Notifier.canNotify(ctx)) {
                    permission.launch(Manifest.permission.POST_NOTIFICATIONS)
                } else set { it.copy(notificationsEnabled = on) }
            }
            val selected = state.accounts.count { it.notifyOnReset }
            SwitchRow(
                str(R.string.set_all_resets),
                if (settings.notifyAllResets) {
                    str(R.string.set_all_resets_on)
                } else {
                    str(R.string.set_all_resets_off, selected)
                },
                settings.notifyAllResets, settings.notificationsEnabled,
            ) { on -> set { it.copy(notifyAllResets = on) } }
            AnimatedVisibility(settings.notificationsEnabled && !exactAllowed) {
                ListItem(
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    modifier = Modifier.clickable {
                        if (Build.VERSION.SDK_INT >= 31) {
                            ctx.startActivity(
                                Intent(android.provider.Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:${ctx.packageName}")),
                            )
                        }
                    },
                    leadingContent = { Icon(Icons.Outlined.Alarm, null, tint = MaterialTheme.colorScheme.error) },
                    headlineContent = { Text(str(R.string.set_exact)) },
                    supportingContent = { Text(str(R.string.set_exact_sub)) },
                )
            }
            SwitchRow(str(R.string.set_only_exhausted), str(R.string.set_only_exhausted_sub),
                settings.notifyOnlyIfExhausted, settings.notificationsEnabled) { on -> set { it.copy(notifyOnlyIfExhausted = on) } }
            SwitchRow(str(R.string.set_when_exhausted), str(R.string.set_when_exhausted_sub),
                settings.notifyOnExhausted, settings.notificationsEnabled) { on -> set { it.copy(notifyOnExhausted = on) } }
            Spacer(Modifier.height(8.dp))
            Text(str(R.string.set_bg_refresh), style = MaterialTheme.typography.bodyLarge)
            Spacer(Modifier.height(8.dp))
            Segmented(listOf(15, 30, 60), settings.refreshMinutes, { str(R.string.minutes, it) }) { m ->
                set { it.copy(refreshMinutes = m) }
                Background.schedulePeriodic(ctx, m, replace = true)
            }
        }

        PcSection(state.pcs)

        Card(Modifier.fillMaxWidth()) {
            val version = runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName }.getOrNull()
            ListItem(
                colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                leadingContent = { Icon(Icons.Outlined.Info, null) },
                headlineContent = { Text(str(R.string.about)) },
                supportingContent = {
                    Text(str(R.string.about_body, version ?: ""))
                },
            )
            ListItem(
                colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                modifier = Modifier.clickable { reportProblem(ctx, state) },
                leadingContent = { Icon(Icons.Outlined.BugReport, null) },
                headlineContent = { Text(str(R.string.report_bug)) },
                supportingContent = { Text(str(R.string.report_bug_sub)) },
            )
            ListItem(
                colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                modifier = Modifier.clickable { showPrivacy = true },
                leadingContent = { Icon(Icons.Outlined.PrivacyTip, null) },
                headlineContent = { Text(str(R.string.privacy)) },
                supportingContent = { Text(str(R.string.privacy_sub)) },
            )
            ListItem(
                colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                modifier = Modifier.clickable { showSupport = true },
                leadingContent = { Icon(Icons.Outlined.Favorite, null, tint = MaterialTheme.colorScheme.error) },
                headlineContent = { Text(str(R.string.support)) },
                supportingContent = { Text(str(R.string.support_sub)) },
            )
        }
    }
}

/**
 * A settings card. With a [key] its title row folds the card away (an arrow shows which way); the
 * folded state is kept in settings, so big sections stay out of the way across launches.
 */
@Composable
fun Section(title: String, key: String? = null, content: @Composable () -> Unit) {
    val collapsedKeys by remember { Store.state.map { it.settings.collapsed } }.collectAsState(Store.state.value.settings.collapsed)
    val collapsed = key != null && key in collapsedKeys
    val turn by animateFloatAsState(if (collapsed) -90f else 0f, tween(220), label = "fold")
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp)) {
            Row(
                Modifier.fillMaxWidth().then(
                    if (key == null) Modifier else Modifier.clickable {
                        Store.update { s ->
                            val c = s.settings.collapsed
                            s.copy(settings = s.settings.copy(collapsed = if (key in c) c - key else c + key))
                        }
                    },
                ),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                if (key != null) {
                    Icon(
                        Icons.Filled.KeyboardArrowDown,
                        str(if (collapsed) R.string.expand else R.string.collapse),
                        modifier = Modifier.graphicsLayer { rotationZ = turn },
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            AnimatedVisibility(
                !collapsed,
                enter = expandVertically(tween(260)) + fadeIn(tween(260)),
                exit = shrinkVertically(tween(220)) + fadeOut(tween(180)),
            ) {
                Column {
                    Spacer(Modifier.height(12.dp))
                    content()
                }
            }
        }
    }
}

@Composable
private fun <T> Segmented(options: List<T>, selected: T, label: (T) -> String, onSelect: (T) -> Unit) {
    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
        options.forEachIndexed { i, o ->
            SegmentedButton(
                selected = o == selected,
                onClick = { onSelect(o) },
                shape = SegmentedButtonDefaults.itemShape(i, options.size),
            ) { Text(label(o)) }
        }
    }
}

@Composable
private fun SwitchRow(title: String, subtitle: String, checked: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    ListItem(
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        modifier = Modifier.clickable(enabled = enabled) { onChange(!checked) },
        headlineContent = { Text(title) },
        supportingContent = { Text(subtitle) },
        trailingContent = { Switch(checked = checked, onCheckedChange = onChange, enabled = enabled) },
    )
}
