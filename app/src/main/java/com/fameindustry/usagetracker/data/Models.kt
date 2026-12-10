package com.fameindustry.usagetracker.data

import com.fameindustry.usagetracker.R
import com.fameindustry.usagetracker.str
import androidx.annotation.StringRes
import kotlinx.serialization.Serializable

/** The three things on the "+" menu. */
enum class Brand(val title: String, val color: Long) {
    CLAUDE("Claude", 0xFFD97757),
    CHATGPT("ChatGPT", 0xFF10A37F),
    GEMINI("Gemini", 0xFF4285F4),
}

/**
 * What a block tracks. Claude has one shared limit for chat and agent;
 * OpenAI and Google split chat and agent limits, so they get two kinds each.
 */
enum class ProviderKind(val brand: Brand, val title: String, @StringRes val subtitle: Int) {
    CLAUDE(Brand.CLAUDE, "Claude", R.string.kind_claude_sub),
    CHATGPT(Brand.CHATGPT, "ChatGPT", R.string.kind_chatgpt_sub),
    CODEX(Brand.CHATGPT, "Codex", R.string.kind_codex_sub),
    GEMINI_CHAT(Brand.GEMINI, "Gemini", R.string.kind_gemini_chat_sub),
    GEMINI(Brand.GEMINI, "Gemini CLI", R.string.kind_gemini_sub),
    ANTIGRAVITY(Brand.GEMINI, "Antigravity", R.string.kind_antigravity_sub),
}

fun Brand.kinds(): List<ProviderKind> = ProviderKind.entries.filter { it.brand == this }

@Serializable
data class LimitWindow(
    val id: String,
    val label: String,
    /** 0..100, or null when the provider only gives a count (see [detail]). */
    val usedPercent: Float? = null,
    /** Epoch millis of the next reset, if known. */
    val resetsAt: Long? = null,
    val detail: String? = null,
    /** For counters (ChatGPT features): uses left, and the most ever seen left, taken as the full allowance. */
    val remaining: Int? = null,
    val total: Int? = null,
    /** From the PC companion (Antigravity): group name and "5h" / "week", so the phone can word the label. */
    val group: String? = null,
    val win: String? = null,
)

@Serializable
data class Snapshot(
    /** Last successful fetch; 0 if none yet. */
    val fetchedAt: Long,
    val windows: List<LimitWindow> = emptyList(),
    val error: String? = null,
)

@Serializable
data class Account(
    val id: String,
    val kind: ProviderKind,
    val name: String,
    /** Email or account label returned by the provider. */
    val identity: String? = null,
    val creds: Map<String, String> = emptyMap(),
    val notifyOnReset: Boolean = false,
    val snapshot: Snapshot? = null,
    val createdAt: Long = System.currentTimeMillis(),
    /** Set after HTTP 429: don't call the provider again before this time. */
    val retryAt: Long? = null,
    /** Subscription shown under the block's arrow; re-read at most every 12 h. */
    val plan: String? = null,
    val planUntil: Long? = null,
    val planRenews: Boolean? = null,
    val planCheckedAt: Long = 0,
)

enum class LogType { LOGIN, EXHAUSTED, RESET }

@Serializable
data class LogEntry(
    val time: Long,
    val type: LogType,
    val accountId: String,
    val accountName: String,
    val text: String,
    /** Phone model and Android version the login was made from. */
    val device: String? = null,
)

/** Percent of a window consumed on a given day (sum of increases). */
@Serializable
data class UsageDay(
    val accountId: String,
    val windowLabel: String,
    /** Days since epoch, local time. */
    val day: Long,
    val consumedPercent: Float,
)

enum class ThemeMode(@StringRes val title: Int) { SYSTEM(R.string.theme_system), DARK(R.string.theme_dark), LIGHT(R.string.theme_light) }
enum class LimitStyle(@StringRes val title: Int) { BAR(R.string.style_bar), RING(R.string.style_ring), TANK(R.string.style_tank) }

@Serializable
data class Settings(
    val theme: ThemeMode = ThemeMode.SYSTEM,
    val style: LimitStyle = LimitStyle.BAR,
    val notificationsEnabled: Boolean = true,
    /** true: every block notifies on reset; false: only blocks ticked in their ⋮ menu. */
    val notifyAllResets: Boolean = false,
    /** Only notify about a reset if the window had been fully used up. */
    val notifyOnlyIfExhausted: Boolean = false,
    val notifyOnExhausted: Boolean = false,
    val refreshMinutes: Int = 30,
    /** Accent colour (ARGB); null = the built-in indigo. */
    val accent: Long? = null,
    /** Custom bar colour per AI (ProviderKind.name → ARGB); missing = the AI's brand colours. */
    val aiColors: Map<String, Long> = emptyMap(),
    /** Limits tab: one thin line per limit instead of the full cards. */
    val compact: Boolean = false,
    /** Settings sections the user folded away (section keys). */
    val collapsed: Set<String> = emptySet(),
)

/** Token counts per day ("yyyy-MM-dd") and per model: [input, output, cache read, cache write]. */
@Serializable
data class AgentTokens(
    val days: Map<String, List<Long>> = emptyMap(),
    val models: Map<String, List<Long>> = emptyMap(),
    /** Active working time per day (yyyy-MM-dd -> seconds): prompt→reply for Claude/Gemini, task for Codex. */
    val secs: Map<String, Long> = emptyMap(),
)

/** What the PC companion sends: agents are "claude", "codex", "gemini". */
@Serializable
data class TokenSummary(
    val v: Int = 1,
    val host: String? = null,
    val at: Long = 0,
    val agents: Map<String, AgentTokens> = emptyMap(),
    /** Antigravity quota read from the running desktop app on the PC (limits, not tokens). */
    val antigravity: List<LimitWindow> = emptyList(),
)

/** A computer paired by QR code; its summaries arrive encrypted through a relay topic. */
@Serializable
data class PairedPc(
    val id: String,
    val topic: String,
    /** AES-256-GCM key, base64url. Never leaves the phone. */
    val key: String,
    val pairedAt: Long = System.currentTimeMillis(),
    val lastMessageId: String? = null,
    val summary: TokenSummary? = null,
    val error: String? = null,
)

@Serializable
data class AppState(
    val accounts: List<Account> = emptyList(),
    val logs: List<LogEntry> = emptyList(),
    val usage: List<UsageDay> = emptyList(),
    val settings: Settings = Settings(),
    val pcs: List<PairedPc> = emptyList(),
)
