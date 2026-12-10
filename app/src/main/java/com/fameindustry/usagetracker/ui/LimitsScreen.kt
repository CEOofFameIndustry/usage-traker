package com.fameindustry.usagetracker.ui

import com.fameindustry.usagetracker.R
import com.fameindustry.usagetracker.str
import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.material.icons.outlined.Event
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.fameindustry.usagetracker.data.Store
import com.fameindustry.usagetracker.data.ProviderKind
import com.fameindustry.usagetracker.net.AppScope
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.NotificationsActive
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.fameindustry.usagetracker.data.Account
import com.fameindustry.usagetracker.data.Accounts
import com.fameindustry.usagetracker.data.AppState
import com.fameindustry.usagetracker.data.Brand
import com.fameindustry.usagetracker.data.LimitStyle
import com.fameindustry.usagetracker.work.Notifier
import com.fameindustry.usagetracker.work.Refresher
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LimitsScreen(state: AppState, onAdd: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var refreshing by remember { mutableStateOf(false) }
    val now by rememberNow()
    val haptics = LocalHapticFeedback.current

    // Local copy so dragging is instant; written back to the store when the drag ends.
    // While a drag is in progress, store updates (a background refresh finishing) must not
    // replace the list under the finger, or the card jumps.
    var list by remember { mutableStateOf(state.accounts) }
    var dragging by remember { mutableStateOf(false) }
    LaunchedEffect(state.accounts, dragging) { if (!dragging) list = state.accounts }
    val listState = rememberLazyListState()
    val reorder = rememberReorderableLazyListState(listState) { from, to ->
        list = list.toMutableList().apply { add(to.index, removeAt(from.index)) }
        haptics.performHapticFeedback(HapticFeedbackType.SegmentFrequentTick)
    }

    Box(Modifier.fillMaxSize()) {
        PullToRefreshBox(
            isRefreshing = refreshing,
            onRefresh = {
                scope.launch {
                    refreshing = true
                    Refresher.refreshAll(ctx)
                    refreshing = false
                }
            },
            modifier = Modifier.fillMaxSize(),
        ) {
            if (list.isEmpty()) {
                EmptyLimits()
            } else {
                LazyColumn(
                    state = listState,
                    contentPadding = PaddingValues(16.dp, 16.dp, 16.dp, 96.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    items(list, key = { it.id }) { acc ->
                        // ReorderableItem already animates the other cards sliding out of the way
                        // (its default animateItemModifier); adding another animateItem() here made
                        // the dragged card fight two animations.
                        ReorderableItem(reorder, key = acc.id) { isDragging ->
                            val elevation by animateDpAsState(
                                if (isDragging) 12.dp else 1.dp, tween(220, easing = FastOutSlowInEasing), label = "drag",
                            )
                            // The lifted card grows a little, like it's picked up. No bounce: it reads as jitter.
                            val scale by animateFloatAsState(
                                if (isDragging) 1.03f else 1f, tween(220, easing = FastOutSlowInEasing), label = "dragScale",
                            )
                            AccountCard(
                                acc = acc,
                                style = state.settings.style,
                                compact = state.settings.compact,
                                now = now,
                                elevation = elevation.value,
                                modifier = Modifier
                                    .graphicsLayer { scaleX = scale; scaleY = scale }
                                    .longPressDraggableHandle(
                                        onDragStarted = {
                                            dragging = true
                                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                        },
                                        onDragStopped = {
                                            Accounts.reorder(list.map { it.id })
                                            dragging = false
                                        },
                                    ),
                            )
                        }
                    }
                }
            }
        }
        // FAB pops in with a small bounce when the tab opens.
        val fabScale = remember { Animatable(if (PlayedOnce.first("fab")) 0f else 1f) }
        LaunchedEffect(Unit) {
            fabScale.animateTo(1f, spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessLow))
        }
        FloatingActionButton(
            onClick = onAdd,
            shape = CircleShape,
            modifier = Modifier.align(Alignment.BottomEnd).padding(20.dp)
                .graphicsLayer { scaleX = fabScale.value; scaleY = fabScale.value },
        ) { Icon(Icons.Filled.Add, str(R.string.cd_add)) }
    }

    // On open: pull PC data then refresh everything (Antigravity fills from the PC; others are gap-limited).
    LaunchedEffect(Unit) { Refresher.refreshAll(ctx) }
    // Instant fetch for a just-added account.
    LaunchedEffect(state.accounts.count { it.snapshot == null }) {
        state.accounts.filter { it.snapshot == null }.forEach { scope.launch { Refresher.refresh(ctx, it.id) } }
    }
}

@Composable
private fun EmptyLimits() {
    // LazyColumn so pull-to-refresh still has something scrollable.
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(32.dp)) {
        item {
            Column(Modifier.fillMaxWidth().padding(top = 120.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(str(R.string.empty_title), style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(8.dp))
                Text(
                    str(R.string.empty_hint),
                    textAlign = TextAlign.Center,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
fun rememberNow() = remember { mutableLongStateOf(System.currentTimeMillis()) }.also { s ->
    LaunchedEffect(Unit) {
        while (true) {
            delay(30_000)
            s.longValue = System.currentTimeMillis()
        }
    }
}

@Composable
private fun AccountCard(acc: Account, style: LimitStyle, now: Long, elevation: Float, modifier: Modifier, compact: Boolean = false) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var menu by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(false) }
    var expanded by rememberSaveable(acc.id) { mutableStateOf(false) }
    var linkingWeb by remember { mutableStateOf(false) }
    // Opened block lifts a little: slight scale and more shadow on top of growing taller.
    val lift by animateFloatAsState(if (expanded) 1f else 0f, tween(280, easing = FastOutSlowInEasing), label = "lift")

    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        Accounts.setNotify(acc.id, granted)
    }
    fun toggleNotify() {
        val on = !acc.notifyOnReset
        if (on && Build.VERSION.SDK_INT >= 33 && !Notifier.canNotify(ctx)) {
            permission.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            Accounts.setNotify(acc.id, on)
        }
    }

    Card(
        modifier = modifier.fillMaxWidth().graphicsLayer {
            val k = 1f + 0.02f * lift
            scaleX = k; scaleY = k
        },
        elevation = CardDefaults.cardElevation(defaultElevation = (elevation + 6f * lift).dp),
    ) {
        // animateContentSize: the card grows/shrinks smoothly when limits load or an error appears.
        Column(Modifier.animateContentSize(spring(stiffness = Spring.StiffnessMediumLow)).padding(if (compact) 12.dp else 16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                ProviderIcon(acc.kind, if (compact) 28 else 40)
                Hspace(if (compact) 10 else 12)
                Column(Modifier.weight(1f)) {
                    Text(acc.name, style = if (compact) MaterialTheme.typography.titleSmall else MaterialTheme.typography.titleMedium,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (!compact) Text(
                        listOfNotNull(acc.kind.title, acc.identity).distinct().joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
                AnimatedVisibility(acc.notifyOnReset, enter = scaleIn() + fadeIn(), exit = scaleOut() + fadeOut()) {
                    Icon(Icons.Outlined.NotificationsActive, str(R.string.cd_notif_on),
                        tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
                }
                Box {
                    IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, str(R.string.cd_menu)) }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        DropdownMenuItem(
                            text = { Text(str(R.string.menu_rename)) },
                            leadingIcon = { Icon(Icons.Outlined.Edit, null) },
                            onClick = { menu = false; renaming = true },
                        )
                        DropdownMenuItem(
                            text = { Text(str(R.string.menu_notify)) },
                            leadingIcon = { Icon(Icons.Outlined.Notifications, null) },
                            trailingIcon = { Checkbox(checked = acc.notifyOnReset, onCheckedChange = null) },
                            onClick = { menu = false; toggleNotify() },
                        )
                        if (acc.kind == ProviderKind.CLAUDE && acc.creds["session_key"] == null) {
                            DropdownMenuItem(
                                text = { Text(str(R.string.menu_claude_date)) },
                                leadingIcon = { Icon(Icons.Outlined.Event, null) },
                                onClick = { menu = false; linkingWeb = true },
                            )
                        }
                        DropdownMenuItem(
                            text = { Text(str(R.string.menu_refresh)) },
                            leadingIcon = { Icon(Icons.Outlined.Refresh, null) },
                            onClick = {
                                menu = false
                                scope.launch { loading = true; Refresher.refresh(ctx, acc.id); loading = false }
                            },
                        )
                        DropdownMenuItem(
                            text = { Text(str(R.string.delete), color = MaterialTheme.colorScheme.error) },
                            leadingIcon = { Icon(Icons.Outlined.Delete, null, tint = MaterialTheme.colorScheme.error) },
                            onClick = { menu = false; deleting = true },
                        )
                    }
                }
            }

            Spacer(Modifier.height(if (compact) 6.dp else 16.dp))
            val snap = acc.snapshot
            val firstLoad = snap == null || (loading && snap.windows.isEmpty())
            // Crossfade from the loading row to the limits, and between bar/ring styles.
            AnimatedContent(
                targetState = if (firstLoad) null else style,
                transitionSpec = { fadeIn(tween(300)) togetherWith fadeOut(tween(200)) },
                label = "limits",
            ) { st ->
                if (st == null) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                        Hspace(8)
                        Text(str(R.string.loading_limits), style = MaterialTheme.typography.bodyMedium)
                    }
                } else if (compact) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        snap?.windows.orEmpty().forEach { CompactLimitRow(it, now, "${acc.id}:${it.id}:c", acc.kind) }
                    }
                } else {
                    LimitWindows(snap?.windows.orEmpty(), st, now, animKey = acc.id, kind = acc.kind)
                }
            }
            AnimatedVisibility(snap?.error != null, enter = fadeIn() + expandVertically(), exit = fadeOut() + shrinkVertically()) {
                Row(
                    Modifier.padding(top = 10.dp).fillMaxWidth()
                        .background(MaterialTheme.colorScheme.errorContainer, RoundedCornerShape(10.dp))
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Outlined.ErrorOutline, null, tint = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.size(16.dp))
                    Hspace(8)
                    Text(snap?.error.orEmpty(), color = MaterialTheme.colorScheme.onErrorContainer,
                        style = MaterialTheme.typography.bodySmall, maxLines = 3, overflow = TextOverflow.Ellipsis)
                }
            }
            // Compact view: no footer (updated time, subscription arrow); the error above still shows.
            if (!compact) Row(Modifier.padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    when {
                        loading -> str(R.string.refreshing)
                        snap != null && snap.fetchedAt > 0 -> str(R.string.updated_ago, ago(snap.fetchedAt, now))
                        else -> ""
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                // Bottom-right arrow: opens subscription details; turns upside down while open.
                IconButton(onClick = {
                    expanded = !expanded
                    if (expanded && acc.planCheckedAt == 0L) AppScope.launch { Refresher.checkPlan(acc.id) }
                }, modifier = Modifier.size(32.dp)) {
                    Icon(
                        Icons.Filled.KeyboardArrowDown,
                        if (expanded) str(R.string.collapse) else str(R.string.subscription),
                        modifier = Modifier.graphicsLayer { rotationZ = 180f * lift },
                    )
                }
            }
            AnimatedVisibility(
                expanded && !compact,
                enter = expandVertically(tween(280, easing = FastOutSlowInEasing)) + fadeIn(tween(280)),
                exit = shrinkVertically(tween(220, easing = FastOutSlowInEasing)) + fadeOut(tween(180)),
            ) { PlanDetails(acc, now) }
        }
    }

    if (linkingWeb) {
        // Full-screen claude.ai login; its session cookie is only used to read the billing date.
        Dialog(onDismissRequest = { linkingWeb = false }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
            ClaudeWebLogin(
                onBack = { linkingWeb = false },
                onSessionKey = { key ->
                    linkingWeb = false
                    Store.updateAccount(acc.id) { it.copy(creds = it.creds + ("session_key" to key), planCheckedAt = 0) }
                    expanded = true
                    AppScope.launch { Refresher.checkPlan(acc.id) }
                },
            )
        }
    }

    if (renaming) {
        var name by remember { mutableStateOf(acc.name) }
        AlertDialog(
            onDismissRequest = { renaming = false },
            title = { Text(str(R.string.menu_rename)) },
            text = { OutlinedTextField(name, { name = it }, singleLine = true, label = { Text(str(R.string.name)) }) },
            confirmButton = {
                TextButton(enabled = name.isNotBlank(), onClick = { Accounts.rename(acc.id, name); renaming = false }) {
                    Text(str(R.string.save))
                }
            },
            dismissButton = { TextButton(onClick = { renaming = false }) { Text(str(R.string.cancel)) } },
        )
    }
    if (deleting) {
        AlertDialog(
            onDismissRequest = { deleting = false },
            title = { Text(str(R.string.delete_q, acc.name)) },
            text = { Text(str(R.string.delete_body)) },
            confirmButton = {
                TextButton(onClick = { Accounts.remove(ctx, acc.id); deleting = false }) {
                    Text(str(R.string.delete), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(onClick = { deleting = false }) { Text(str(R.string.cancel)) } },
        )
    }
}

/** What the arrow reveals: plan, paid-until date and renewal, as far as the provider tells. */
@Composable
private fun PlanDetails(acc: Account, now: Long) {
    Column(
        Modifier.fillMaxWidth().padding(top = 4.dp)
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f), RoundedCornerShape(12.dp))
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (acc.planCheckedAt == 0L) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp)
                Hspace(8)
                Text(str(R.string.plan_loading), style = MaterialTheme.typography.bodySmall)
            }
            return@Column
        }
        DetailRow(str(R.string.subscription), acc.plan ?: str(R.string.plan_unknown))
        val until = acc.planUntil
        DetailRow(
            if (acc.planRenews == true) str(R.string.plan_next_charge) else str(R.string.plan_valid_until),
            if (until != null) {
                val days = ((until - now) / 86_400_000L).coerceAtLeast(0)
                "${formatDate(until)} · ${if (until > now) str(R.string.plan_in_days, days.toInt()) else str(R.string.plan_past)}"
            } else {
                str(R.string.plan_not_reported)
            },
        )
        acc.planRenews?.let { DetailRow(str(R.string.plan_autorenew), if (it) str(R.string.on) else str(R.string.off)) }
        if (until == null && acc.kind == ProviderKind.CLAUDE) {
            Text(
                str(R.string.plan_claude_hint),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun DetailRow(label: String, value: String) {
    Row {
        Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f))
        Text(value, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold)
    }
}
