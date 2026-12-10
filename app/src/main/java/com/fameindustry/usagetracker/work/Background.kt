package com.fameindustry.usagetracker.work

import com.fameindustry.usagetracker.str
import android.Manifest
import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.fameindustry.usagetracker.MainActivity
import com.fameindustry.usagetracker.R
import com.fameindustry.usagetracker.data.Account
import com.fameindustry.usagetracker.data.LimitWindow
import com.fameindustry.usagetracker.data.ProviderKind
import com.fameindustry.usagetracker.data.LogType
import com.fameindustry.usagetracker.data.Snapshot
import com.fameindustry.usagetracker.data.Store
import com.fameindustry.usagetracker.data.UsageDay
import com.fameindustry.usagetracker.net.HttpException
import com.fameindustry.usagetracker.net.Providers
import com.fameindustry.usagetracker.net.catching
import com.fameindustry.usagetracker.net.friendlyError
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import java.util.TimeZone
import java.util.concurrent.TimeUnit
import kotlin.math.abs

object Refresher {
    suspend fun refreshAll(ctx: Context) = coroutineScope {
        // PCs first, so an Antigravity block can fall back to the quota its desktop app reported.
        com.fameindustry.usagetracker.net.PcSync.refreshAll()
        Store.state.value.accounts.map { async { refresh(ctx, it.id) } }.awaitAll()
    }

    /** Newest Antigravity quota any paired PC reported, or null. */
    private fun pcAntigravity(): List<LimitWindow>? = Store.state.value.pcs
        .mapNotNull { pc -> pc.summary?.takeIf { it.antigravity.isNotEmpty() } }
        .maxByOrNull { it.at }?.antigravity
        ?.map { w ->
            // The PC sends "5h" / "week"; word it in the phone's language.
            val win = when (w.win) { "5h" -> str(R.string.win_5h); "week" -> str(R.string.win_week); else -> null }
            if (w.group != null && win != null) w.copy(label = "${w.group} · $win") else w
        }

    private val inFlight = java.util.Collections.synchronizedSet(mutableSetOf<String>())
    private const val MIN_GAP_MS = 30_000L

    suspend fun refresh(ctx: Context, id: String) {
        if (!inFlight.add(id)) return
        try {
            doRefresh(ctx, id)
        } finally {
            inFlight.remove(id)
        }
    }

    private suspend fun doRefresh(ctx: Context, id: String) {
        val acc = Store.account(id) ?: return
        val now = System.currentTimeMillis()
        // Antigravity quota can't be read from the phone (Google scopes it to the app), so when a
        // paired PC with the Antigravity app running reports it, show that instead of a 403.
        if (acc.kind == ProviderKind.ANTIGRAVITY) {
            val pc = pcAntigravity()
            if (pc != null) {
                val windows = pc.map { withAllowance(it, acc.snapshot?.windows?.find { o -> o.id == it.id }) }
                windows.forEach { ResetAlarms.schedule(ctx, acc.id, it) }
                Store.updateAccount(id) { it.copy(retryAt = null, snapshot = Snapshot(now, windows, null)) }
                return
            }
        }
        if (acc.retryAt != null && now < acc.retryAt) return
        // Pull-to-refresh spam is what gets accounts rate limited; one call per 30 s is plenty.
        val last = acc.snapshot
        if (last != null && last.error == null && now - last.fetchedAt < MIN_GAP_MS) return

        val result = catching { Providers.fetch(acc) }
        val old = acc.snapshot?.windows.orEmpty().associateBy { it.id }
        result.onFailure { e ->
            val retryAt = (e as? HttpException)?.takeIf { it.code == 429 }
                ?.let { now + ((it.retryAfterSec ?: 300L).coerceIn(60L, 3600L) * 1000) }
            val msg = friendlyError(e) + (retryAt?.let { str(R.string.bg_next_try, hhmm(it)) } ?: "")
            Store.updateAccount(id) {
                it.copy(
                    retryAt = retryAt,
                    snapshot = Snapshot(it.snapshot?.fetchedAt ?: 0L, old.values.toList(), msg),
                )
            }
        }
        val fetched = result.getOrNull() ?: return
        val settings = Store.state.value.settings
        val windows = fetched.windows.map { withAllowance(it, old[it.id]) }

        for (w in windows) {
            val prev = old[w.id]
            val used = w.usedPercent ?: continue
            if (prev?.usedPercent != null && prev.usedPercent < 100f && used >= 100f) {
                Store.log(LogType.EXHAUSTED, acc, str(R.string.log_exhausted, w.label))
                if (settings.notifyOnExhausted && wantsNotifications(acc)) {
                    Notifier.show(ctx, "${acc.id}:${w.id}:x", notifTitle(acc), str(R.string.log_exhausted, w.label) + resetSuffix(w))
                }
            }
            recordUsage(acc, prev, w)
            ResetAlarms.schedule(ctx, acc.id, w)
        }
        Store.updateAccount(id) {
            it.copy(creds = fetched.creds, retryAt = null, snapshot = Snapshot(System.currentTimeMillis(), windows))
        }
        if (System.currentTimeMillis() - acc.planCheckedAt > PLAN_EVERY_MS) checkPlan(id)
    }

    private const val PLAN_EVERY_MS = 12 * 3_600_000L

    /** Plan and paid-until date. Failures are fine: the card just says the provider doesn't tell. */
    suspend fun checkPlan(id: String) {
        val acc = Store.account(id) ?: return
        val info = catching { Providers.plan(acc) }.getOrNull()
        Store.updateAccount(id) {
            if (info == null) it.copy(planCheckedAt = System.currentTimeMillis())
            else it.copy(plan = info.plan ?: it.plan, planUntil = info.until, planRenews = info.renews,
                planCheckedAt = System.currentTimeMillis())
        }
    }

    /**
     * ChatGPT only says how many uses are left, not out of how many. The largest "left" ever seen
     * is the full allowance (it's what a fresh period starts with), which turns the counter into a bar.
     */
    private fun withAllowance(w: LimitWindow, prev: LimitWindow?): LimitWindow {
        val left = w.remaining ?: return w
        val total = maxOf(prev?.total ?: 0, left)
        val used = if (total == 0) 100f else (total - left) * 100f / total
        return w.copy(total = total, usedPercent = used)
    }

    /** Adds what was consumed since the previous fetch to today's bucket. */
    private fun recordUsage(acc: Account, prev: LimitWindow?, w: LimitWindow) {
        val before = prev?.usedPercent ?: return
        val now = w.usedPercent ?: return
        val sameWindow = prev.resetsAt == null || w.resetsAt == null || abs(prev.resetsAt - w.resetsAt) < 10 * 60_000
        val delta = if (sameWindow || now >= before) (now - before).coerceAtLeast(0f) else now
        if (delta <= 0f) return
        val day = today()
        Store.update { s ->
            val existing = s.usage.find { it.accountId == acc.id && it.windowLabel == w.label && it.day == day }
            val rest = s.usage - listOfNotNull(existing).toSet()
            s.copy(usage = rest + UsageDay(acc.id, w.label, day, (existing?.consumedPercent ?: 0f) + delta))
        }
    }

    fun cancelFor(ctx: Context, acc: Account) {
        acc.snapshot?.windows?.forEach { ResetAlarms.cancel(ctx, acc.id, it.id) }
    }
}

/** "Claude · Робочий": which AI it is, then the block name (without repeating the AI's name). */
fun notifTitle(acc: Account): String =
    if (acc.name.contains(acc.kind.title, ignoreCase = true)) acc.name else "${acc.kind.title} · ${acc.name}"

/** Global switch, then either "all blocks" or only the blocks ticked in their ⋮ menu. */
fun wantsNotifications(acc: Account): Boolean {
    val s = Store.state.value.settings
    return s.notificationsEnabled && (s.notifyAllResets || acc.notifyOnReset)
}

fun today(): Long {
    val now = System.currentTimeMillis()
    return (now + TimeZone.getDefault().getOffset(now)) / 86_400_000L
}

private fun hhmm(ms: Long) = java.text.SimpleDateFormat("HH:mm", com.fameindustry.usagetracker.appLocale()).format(ms)

private fun resetSuffix(w: LimitWindow): String {
    val at = w.resetsAt ?: return ""
    return str(R.string.bg_reset_at, java.text.SimpleDateFormat("HH:mm, d MMM", com.fameindustry.usagetracker.appLocale()).format(at))
}

class RefreshWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        Store.init(applicationContext)
        Refresher.refreshAll(applicationContext)
        return Result.success()
    }
}

/**
 * Exact alarms at each window's reset time. WorkManager can run minutes late in Doze;
 * setExactAndAllowWhileIdle fires on the second, so the notification lands right at the reset.
 */
object ResetAlarms {
    private fun intent(ctx: Context, accountId: String, windowId: String, at: Long = 0): PendingIntent =
        PendingIntent.getBroadcast(
            ctx,
            "$accountId:$windowId".hashCode(),
            Intent(ctx, ResetReceiver::class.java)
                .putExtra("account", accountId).putExtra("window", windowId).putExtra("at", at),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

    fun canBeExact(ctx: Context): Boolean = Build.VERSION.SDK_INT < 31 ||
        ctx.getSystemService(AlarmManager::class.java).canScheduleExactAlarms()

    fun schedule(ctx: Context, accountId: String, w: LimitWindow) {
        val at = w.resetsAt ?: return
        if (at <= System.currentTimeMillis() || (w.usedPercent ?: 0f) <= 0f) return
        val am = ctx.getSystemService(AlarmManager::class.java)
        val pi = intent(ctx, accountId, w.id, at)
        if (canBeExact(ctx)) {
            am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
        } else {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
        }
    }

    fun cancel(ctx: Context, accountId: String, windowId: String) {
        ctx.getSystemService(AlarmManager::class.java).cancel(intent(ctx, accountId, windowId))
    }

    /** Alarms don't survive a reboot or an app update; rebuild them from the saved limits. */
    fun rescheduleAll(ctx: Context) {
        Store.state.value.accounts.forEach { acc -> acc.snapshot?.windows?.forEach { schedule(ctx, acc.id, it) } }
    }
}

/** Fires at a window's reset time: logs it, notifies straight away, then refreshes a minute later. */
class ResetReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        Store.init(ctx)
        val acc = Store.account(intent.getStringExtra("account") ?: return) ?: return
        val w = acc.snapshot?.windows?.find { it.id == intent.getStringExtra("window") } ?: return
        val at = intent.getLongExtra("at", 0)
        if (w.resetsAt == null || abs(w.resetsAt - at) > 60_000) return // superseded by a newer reset time

        val wasExhausted = (w.usedPercent ?: 0f) >= 100f
        Store.log(LogType.RESET, acc, str(R.string.log_reset, w.label))
        val s = Store.state.value.settings
        // A fresh 5-hour window is useless while the weekly limit is still used up: stay quiet until that resets.
        val now = System.currentTimeMillis()
        val weeklyBlocks = acc.snapshot?.windows.orEmpty().any { o ->
            o.id != w.id && (o.id == "seven_day" || o.label == str(R.string.win_week)) && (o.usedPercent ?: 0f) >= 100f && (o.resetsAt ?: 0L) > now + 60_000
        }
        if (wantsNotifications(acc) && !weeklyBlocks && (!s.notifyOnlyIfExhausted || wasExhausted)) {
            Notifier.show(ctx, "${acc.id}:${w.id}", notifTitle(acc), str(R.string.notif_reset, w.label))
        }
        // Give the provider a minute to roll the window over before re-reading it.
        WorkManager.getInstance(ctx).enqueueUniqueWork(
            "after_reset_${acc.id}",
            ExistingWorkPolicy.REPLACE,
            OneTimeWorkRequestBuilder<RefreshOneWorker>()
                .setInitialDelay(60, TimeUnit.SECONDS)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .setInputData(workDataOf("account" to acc.id))
                .build(),
        )
    }
}

class RefreshOneWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        Store.init(applicationContext)
        inputData.getString("account")?.let { Refresher.refresh(applicationContext, it) }
        return Result.success()
    }
}

/** Reboot, app update, or the exact-alarm permission being granted: put the reset alarms back. */
class RescheduleReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        Store.init(ctx)
        ResetAlarms.rescheduleAll(ctx)
    }
}

object Background {
    fun schedulePeriodic(ctx: Context, minutes: Int, replace: Boolean = false) {
        val req = PeriodicWorkRequestBuilder<RefreshWorker>(minutes.coerceAtLeast(15).toLong(), TimeUnit.MINUTES)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .build()
        WorkManager.getInstance(ctx).enqueueUniquePeriodicWork(
            "refresh",
            if (replace) ExistingPeriodicWorkPolicy.UPDATE else ExistingPeriodicWorkPolicy.KEEP,
            req,
        )
    }
}

object Notifier {
    private const val CHANNEL = "limits"

    fun createChannel(ctx: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        ctx.getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, str(R.string.channel_name), NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = str(R.string.channel_desc)
            },
        )
    }

    fun canNotify(ctx: Context) = Build.VERSION.SDK_INT < 33 ||
        ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    fun show(ctx: Context, key: String, title: String, text: String) {
        if (!canNotify(ctx)) return
        val open = PendingIntent.getActivity(
            ctx, 0, Intent(ctx, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val n = NotificationCompat.Builder(ctx, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        try {
            NotificationManagerCompat.from(ctx).notify(key.hashCode(), n)
        } catch (_: SecurityException) {
        }
    }
}
