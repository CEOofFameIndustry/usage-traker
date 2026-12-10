package com.fameindustry.usagetracker

import android.os.Bundle
import kotlinx.coroutines.launch
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.DataUsage
import androidx.compose.material.icons.outlined.BarChart
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.ViewAgenda
import androidx.compose.material.icons.outlined.ViewHeadline
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.material3.IconButton
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import com.fameindustry.usagetracker.data.AppState
import com.fameindustry.usagetracker.data.ProviderKind
import com.fameindustry.usagetracker.data.Store
import com.fameindustry.usagetracker.ui.AddSheet
import com.fameindustry.usagetracker.ui.ConnectScreen
import com.fameindustry.usagetracker.ui.LimitsScreen
import com.fameindustry.usagetracker.ui.UsageScreen
import com.fameindustry.usagetracker.ui.SettingsScreen
import com.fameindustry.usagetracker.ui.theme.UsageTrakerTheme

class MainActivity : ComponentActivity() {
    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        handlePairLink(intent)
    }

    /** usagetraker://pair?code=ut1:… — what the PC program's QR holds, so a camera app can open it directly. */
    private fun handlePairLink(i: android.content.Intent?) {
        val data = i?.data ?: return
        if (data.scheme != "usagetraker" || data.host != "pair") return
        i.data = null // handle once, not again after a rotation
        com.fameindustry.usagetracker.net.PcSync.parsePairing(data.toString()).fold(
            onSuccess = { pc ->
                if (com.fameindustry.usagetracker.net.PcSync.add(pc)) {
                    com.fameindustry.usagetracker.net.AppScope.launch { com.fameindustry.usagetracker.net.PcSync.refresh(pc.id) }
                    android.widget.Toast.makeText(this, str(R.string.pc_connected), android.widget.Toast.LENGTH_SHORT).show()
                } else {
                    android.widget.Toast.makeText(this, str(R.string.pc_already), android.widget.Toast.LENGTH_SHORT).show()
                }
            },
            onFailure = { android.widget.Toast.makeText(this, it.message.orEmpty(), android.widget.Toast.LENGTH_LONG).show() },
        )
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (savedInstanceState == null) handlePairLink(intent)
        setContent {
            val state by Store.state.collectAsState()
            // Status/navigation bar icons must follow the theme chosen in the app, not only the system's.
            val sysDark = androidx.compose.foundation.isSystemInDarkTheme()
            val dark = when (state.settings.theme) {
                com.fameindustry.usagetracker.data.ThemeMode.SYSTEM -> sysDark
                com.fameindustry.usagetracker.data.ThemeMode.DARK -> true
                com.fameindustry.usagetracker.data.ThemeMode.LIGHT -> false
            }
            androidx.compose.runtime.DisposableEffect(dark) {
                enableEdgeToEdge(
                    statusBarStyle = androidx.activity.SystemBarStyle.auto(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT) { dark },
                    navigationBarStyle = androidx.activity.SystemBarStyle.auto(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT) { dark },
                )
                onDispose {}
            }
            UsageTrakerTheme(mode = state.settings.theme, accent = state.settings.accent, aiColors = state.settings.aiColors) {
                UsageTrakerApp()
            }
        }
    }
}

enum class Tab(@androidx.annotation.StringRes val label: Int, val icon: ImageVector) {
    LIMITS(R.string.tab_limits, Icons.Outlined.DataUsage),
    USAGE(R.string.tab_usage, Icons.Outlined.BarChart),
    SETTINGS(R.string.tab_settings, Icons.Outlined.Settings),
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun UsageTrakerApp() {
    val state by Store.state.collectAsState()
    var tab by rememberSaveable { mutableStateOf(Tab.LIMITS) }
    var adding by rememberSaveable { mutableStateOf(false) }
    var connecting by rememberSaveable { mutableStateOf<ProviderKind?>(null) }

    // Connect screen slides in from the right over the main screen and back out.
    AnimatedContent(
        targetState = connecting,
        transitionSpec = {
            val opening = targetState != null
            val dir = if (opening) 1 else -1
            (slideInHorizontally(tween(350)) { it * dir / 3 } + fadeIn(tween(350))) togetherWith
                (slideOutHorizontally(tween(300)) { -it * dir / 3 } + fadeOut(tween(250)))
        },
        label = "connect",
    ) { kind ->
        if (kind != null) {
            ConnectScreen(kind, onClose = { connecting = null; tab = Tab.LIMITS })
        } else {
            MainScaffold(state, tab, onTab = { tab = it }, onAdd = { adding = true })
        }
    }

    if (adding) {
        AddSheet(onDismiss = { adding = false }, onPick = { adding = false; connecting = it })
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MainScaffold(state: AppState, tab: Tab, onTab: (Tab) -> Unit, onAdd: () -> Unit) {
    Scaffold(
        topBar = {
            CenterAlignedTopAppBar(
                title = {
                    AnimatedContent(tab, transitionSpec = { fadeIn(tween(250)) togetherWith fadeOut(tween(150)) }, label = "title") {
                        Text(str(it.label))
                    }
                },
                actions = {
                    // Limits tab: switch between full cards and one line per limit.
                    AnimatedVisibility(tab == Tab.LIMITS && state.accounts.isNotEmpty(), enter = fadeIn(), exit = fadeOut()) {
                        val compact = state.settings.compact
                        IconButton(onClick = { Store.update { it.copy(settings = it.settings.copy(compact = !compact)) } }) {
                            AnimatedContent(compact, transitionSpec = { fadeIn(tween(200)) togetherWith fadeOut(tween(150)) }, label = "compact") { c ->
                                Icon(
                                    if (c) Icons.Outlined.ViewAgenda else Icons.Outlined.ViewHeadline,
                                    str(if (c) R.string.view_full else R.string.view_compact),
                                )
                            }
                        }
                    }
                },
            )
        },
        bottomBar = {
            NavigationBar {
                Tab.entries.forEach {
                    NavigationBarItem(
                        selected = it == tab,
                        onClick = { onTab(it) },
                        icon = { Icon(it.icon, null) },
                        label = { Text(str(it.label)) },
                    )
                }
            }
        },
    ) { pad ->
        // Tabs slide toward the side of the tab you picked, with a fade.
        AnimatedContent(
            targetState = tab,
            modifier = Modifier.padding(pad),
            transitionSpec = {
                val dir = if (targetState.ordinal > initialState.ordinal) 1 else -1
                (slideInHorizontally(tween(320)) { it * dir / 6 } + fadeIn(tween(320))) togetherWith
                    (slideOutHorizontally(tween(260)) { -it * dir / 6 } + fadeOut(tween(200)))
            },
            label = "tabs",
        ) { t ->
            when (t) {
                Tab.LIMITS -> LimitsScreen(state, onAdd = onAdd)
                Tab.USAGE -> UsageScreen(state)
                Tab.SETTINGS -> SettingsScreen(state)
            }
        }
    }
}
