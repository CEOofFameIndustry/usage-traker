package com.fameindustry.usagetracker.net

import com.fameindustry.usagetracker.R
import com.fameindustry.usagetracker.str
import com.fameindustry.usagetracker.data.Account
import com.fameindustry.usagetracker.data.LimitWindow
import com.fameindustry.usagetracker.data.ProviderKind
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.put
import java.util.TimeZone
import com.fameindustry.usagetracker.data.Store
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/*
 * None of these providers publish an official "subscription usage" API. The endpoints below
 * are the ones their own CLIs / web apps use, so they can change without notice.
 */

data class LoginResult(val identity: String?, val creds: Map<String, String>)
data class FetchResult(val windows: List<LimitWindow>, val creds: Map<String, String>)

/** Subscription plan and, where the provider says, until when it's paid. */
data class PlanInfo(val plan: String? = null, val until: Long? = null, val renews: Boolean? = null)

/** Which account a provider call is for, so a refreshed token can be saved the moment it's issued. */
class AccountRef(val id: String) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<AccountRef>
}

private val refreshLock = Mutex()

/**
 * Refresh tokens rotate: once the provider issues a new one, the old one stops working. So the new
 * creds are saved right away — before, they were saved only if the whole fetch succeeded, and a 429 or
 * a dropped connection on the usage call after a refresh lost them ("Refresh token not found or
 * invalid" on the next try). Refreshes also run one at a time and re-read the stored creds first, so
 * two calls never spend the same refresh token.
 */
private suspend fun refreshed(c: Map<String, String>, refresh: suspend (Map<String, String>) -> Map<String, String>): Map<String, String> {
    val id = currentCoroutineContext()[AccountRef]?.id
    return refreshLock.withLock {
        val latest = id?.let { Store.account(it)?.creds } ?: c
        val exp = latest["expires_at"]?.toLongOrNull()
        if (exp != null && exp - now() > 120_000) return@withLock latest // another call already refreshed
        val fresh = latest + refresh(latest)
        id?.let { Store.updateAccount(it) { a -> a.copy(creds = fresh) } }
        fresh
    }
}

object Providers {
    suspend fun fetch(acc: Account): FetchResult = withContext(AccountRef(acc.id)) { fetchFor(acc) }

    suspend fun plan(acc: Account): PlanInfo = withContext(AccountRef(acc.id)) { plan(acc.kind, acc.creds) }

    private suspend fun fetchFor(acc: Account): FetchResult = when (acc.kind) {
        ProviderKind.CLAUDE -> Claude.fetch(acc.creds)
        ProviderKind.CODEX -> OpenAi.fetchCodex(acc.creds)
        ProviderKind.CHATGPT -> OpenAi.fetchChat(acc.creds)
        ProviderKind.GEMINI_CHAT -> Google.fetchChat(acc.creds)
        ProviderKind.GEMINI -> Google.fetchGemini(acc.creds)
        ProviderKind.ANTIGRAVITY -> Google.fetchAntigravity(acc.creds)
    }

    suspend fun plan(kind: ProviderKind, creds: Map<String, String>): PlanInfo = when (kind) {
        ProviderKind.CLAUDE -> Claude.plan(creds)
        ProviderKind.CODEX, ProviderKind.CHATGPT -> OpenAi.plan(creds)
        else -> Google.plan(creds)
    }
}

private fun pretty(raw: String?): String? = raw?.takeIf { it.isNotBlank() }
    ?.replace('_', ' ')?.split(' ')?.joinToString(" ") { w -> w.replaceFirstChar { it.uppercase() } }

private fun now() = System.currentTimeMillis()

/** Turns a window length into a human label: 18000 s -> "5 годин", 604800 s -> "Тиждень". */
fun windowLabel(seconds: Long?): String = when {
    seconds == null -> str(R.string.win_limit)
    seconds == 18_000L -> str(R.string.win_5h)
    seconds == 604_800L -> str(R.string.win_week)
    seconds == 86_400L -> str(R.string.win_day)
    seconds >= 2_500_000L -> str(R.string.win_month)
    seconds % 86_400L == 0L -> str(R.string.win_days, (seconds / 86_400).toInt())
    seconds % 3600L == 0L -> str(R.string.win_hours, (seconds / 3600).toInt())
    else -> str(R.string.win_mins, (seconds / 60).toInt())
}

// ───────────────────────────── Claude ─────────────────────────────

object Claude {
    // Claude Code's public OAuth client (PKCE, no secret).
    private const val CLIENT_ID = "9d1c250a-e61b-44d9-88ed-5944d1962f5e"
    private const val REDIRECT = "https://platform.claude.com/oauth/code/callback"
    private val TOKEN_URLS = listOf(
        "https://platform.claude.com/v1/oauth/token",
        "https://console.anthropic.com/v1/oauth/token",
    )
    private const val BROWSER_UA =
        "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0 Mobile Safari/537.36"

    fun authorizeUrl(p: Pkce): String = "https://claude.ai/oauth/authorize?code=true" +
        "&client_id=$CLIENT_ID&response_type=code&redirect_uri=${enc(REDIRECT)}" +
        "&scope=${enc("user:profile user:inference")}" +
        "&code_challenge=${p.challenge}&code_challenge_method=S256&state=${p.state}"

    /** [pasted] is what the callback page shows: "code#state" (or just the code). */
    suspend fun exchangeCode(pasted: String, p: Pkce): LoginResult {
        val parts = pasted.trim().split("#")
        val body = buildJsonObject {
            put("grant_type", "authorization_code")
            put("code", parts[0])
            put("state", parts.getOrElse(1) { p.state })
            put("client_id", CLIENT_ID)
            put("redirect_uri", REDIRECT)
            put("code_verifier", p.verifier)
        }.toString()
        val res = tokenRequest(body)
        val creds = oauthCreds(res, null)
        val email = res.at("account", "email_address").str()
            ?: runCatching { profile(creds.getValue("access_token")) }.getOrNull()
        return LoginResult(email, creds)
    }

    /** Session cookie from claude.ai (captured by the in-app login WebView). */
    suspend fun sessionLogin(sessionKey: String): LoginResult {
        val creds = mapOf("method" to "session", "session_key" to sessionKey)
        val account = runCatching { httpJson("https://claude.ai/api/account", headers = webHeaders(sessionKey)) }.getOrNull()
        val email = account.at("email_address").str()
        // Make sure the session actually works before saving it.
        orgId(sessionKey)
        return LoginResult(email, creds)
    }

    suspend fun fetch(creds: Map<String, String>): FetchResult = if (creds["method"] == "session") {
        val key = creds.getValue("session_key")
        val org = creds["org_id"] ?: orgId(key)
        val usage = httpJson("https://claude.ai/api/organizations/$org/usage", headers = webHeaders(key))
        FetchResult(parseUsage(usage), creds + ("org_id" to org))
    } else {
        val c = ensureFresh(creds)
        val usage = httpJson(
            "https://api.anthropic.com/api/oauth/usage",
            headers = mapOf(
                "Authorization" to "Bearer ${c.getValue("access_token")}",
                "anthropic-beta" to "oauth-2025-04-20",
                "User-Agent" to "claude-cli/2.1.0 (external, cli)",
            ),
        )
        FetchResult(parseUsage(usage), c)
    }

    private fun parseUsage(o: JsonObject): List<LimitWindow> = listOf(
        "five_hour" to str(R.string.win_5h),
        "seven_day" to str(R.string.win_week),
        "seven_day_opus" to str(R.string.win_week) + " · Opus",
        "seven_day_sonnet" to str(R.string.win_week) + " · Sonnet",
    ).mapNotNull { (key, label) ->
        val w = o[key].obj() ?: return@mapNotNull null
        val used = w["utilization"].num() ?: return@mapNotNull null
        LimitWindow(key, label, used.toFloat(), w["resets_at"].timeMillis())
    }

    private suspend fun orgId(sessionKey: String): String {
        val orgs = json.parseToJsonElement(http("https://claude.ai/api/organizations", headers = webHeaders(sessionKey))).jsonArray
        return orgs.firstOrNull().at("uuid").str() ?: throw Exception(str(R.string.err_no_org))
    }

    private fun webHeaders(key: String) = mapOf("Cookie" to "sessionKey=$key", "User-Agent" to BROWSER_UA)

    /**
     * OAuth profile gives the plan (Pro / Max 5x / Max 20x) but no billing date. The claude.ai session
     * API also has subscription_details with the next charge or the end of a cancelled plan.
     */
    suspend fun plan(c: Map<String, String>): PlanInfo {
        // A session key exists for "session" accounts, and for OAuth ones the user linked to claude.ai.
        val sessionKey = c["session_key"]
        if (sessionKey != null) {
            val key = sessionKey
            val org = c["org_id"] ?: orgId(key)
            val orgs = json.parseToJsonElement(http("https://claude.ai/api/organizations", headers = webHeaders(key))) as? JsonArray
            val caps = orgs?.firstOrNull { it.at("uuid").str() == org }?.at("capabilities") as? JsonArray
            val name = caps?.mapNotNull { it.str() }?.let { list ->
                when { "claude_max" in list -> "Max"; "claude_pro" in list -> "Pro"; else -> "Free" }
            }
            val d = catching { httpJson("https://claude.ai/api/organizations/$org/subscription_details", headers = webHeaders(key)) }.getOrNull()
            val ending = d?.get("plan_ending_at").timeMillis() ?: d?.get("plan_ending_before").timeMillis()
            val next = d?.get("next_charge_at").timeMillis() ?: d?.get("next_charge_date").timeMillis()
            return PlanInfo(name, ending ?: next, renews = if (ending != null) false else if (next != null) true else null)
        }
        val p = httpJson(
            "https://api.anthropic.com/api/oauth/profile",
            headers = mapOf("Authorization" to "Bearer ${ensureFresh(c).getValue("access_token")}", "anthropic-beta" to "oauth-2025-04-20"),
        )
        val tier = p.at("organization", "rate_limit_tier").str().orEmpty()
        // The profile has no documented billing date; take one if a renewal/expiry-looking field ever appears.
        val until = findDate(p, Regex("renew|period_end|expir|next_charge|ends_at|active_until|valid_until"))
        val type = p.at("organization", "organization_type").str().orEmpty()
        val name = when {
            "20x" in tier -> "Max 20x"
            "5x" in tier -> "Max 5x"
            "max" in type || p.at("account", "has_claude_max").bool() == true -> "Max"
            "pro" in type || p.at("account", "has_claude_pro").bool() == true -> "Pro"
            "team" in type -> "Team"
            "enterprise" in type -> "Enterprise"
            else -> "Free"
        }
        return PlanInfo(name, until)
    }

    private fun findDate(e: kotlinx.serialization.json.JsonElement?, keys: Regex): Long? = when (e) {
        is JsonObject -> e.entries.firstNotNullOfOrNull { (k, v) ->
            if (keys.containsMatchIn(k)) v.timeMillis()?.takeIf { it > now() - 86_400_000L } else null
        } ?: e.values.firstNotNullOfOrNull { findDate(it, keys) }
        is JsonArray -> e.firstNotNullOfOrNull { findDate(it, keys) }
        else -> null
    }

    private suspend fun profile(token: String): String? = httpJson(
        "https://api.anthropic.com/api/oauth/profile",
        headers = mapOf("Authorization" to "Bearer $token", "anthropic-beta" to "oauth-2025-04-20"),
    ).at("account", "email").str()

    private suspend fun ensureFresh(c: Map<String, String>): Map<String, String> {
        val exp = c["expires_at"]?.toLongOrNull() ?: return c
        if (exp - now() > 120_000) return c
        return refreshed(c) { cur ->
            val body = buildJsonObject {
                put("grant_type", "refresh_token")
                put("refresh_token", cur.getValue("refresh_token"))
                put("client_id", CLIENT_ID)
            }.toString()
            oauthCreds(tokenRequest(body), cur["refresh_token"])
        }
    }

    private suspend fun tokenRequest(body: String): JsonObject {
        var last: Exception? = null
        for (url in TOKEN_URLS) {
            try {
                return httpJson(url, "POST", body = body)
            } catch (e: Exception) {
                last = e
            }
        }
        throw last!!
    }
}

/** Standard OAuth token response -> what we persist. */
private fun oauthCreds(res: JsonObject, oldRefresh: String?, extra: Map<String, String> = emptyMap()): Map<String, String> {
    val access = res["access_token"].str() ?: throw Exception(str(R.string.err_no_access))
    val expiresIn = res["expires_in"].num()?.toLong() ?: 3600
    return buildMap {
        put("method", "oauth")
        put("access_token", access)
        (res["refresh_token"].str() ?: oldRefresh)?.let { put("refresh_token", it) }
        put("expires_at", (now() + expiresIn * 1000).toString())
        putAll(extra)
    }
}

// ───────────────────────────── OpenAI (ChatGPT / Codex) ─────────────────────────────

object OpenAi {
    // Codex CLI's public OAuth client; its redirect is fixed to localhost:1455.
    private const val CLIENT_ID = "app_EMoamEEZ73f0CkXaXp7hrann"
    private const val PORT = 1455
    private const val REDIRECT = "http://localhost:$PORT/auth/callback"
    private const val TOKEN_URL = "https://auth.openai.com/oauth/token"

    /**
     * [awaitForeground] suspends until the app is visible again: Android cuts network access for
     * background apps on many phones, and the redirect arrives while the browser is still in front.
     */
    suspend fun login(openBrowser: (String) -> Unit, awaitForeground: suspend () -> Unit): LoginResult {
        val p = Pkce()
        LoopbackServer(PORT).use { server ->
            openBrowser(
                "https://auth.openai.com/oauth/authorize?response_type=code&client_id=$CLIENT_ID" +
                    "&redirect_uri=${enc(REDIRECT)}&scope=${enc("openid profile email offline_access")}" +
                    "&code_challenge=${p.challenge}&code_challenge_method=S256" +
                    "&id_token_add_organizations=true&codex_cli_simplified_flow=true&state=${p.state}",
            )
            val q = server.awaitRedirect()
            awaitForeground()
            q["error"]?.let { throw Exception(str(R.string.err_login_cancelled, it)) }
            if (q["state"] != p.state) throw Exception(str(R.string.err_bad_state))
            val res = httpJson(
                TOKEN_URL, "POST",
                body = form(
                    "grant_type" to "authorization_code", "code" to q.getValue("code"),
                    "redirect_uri" to REDIRECT, "client_id" to CLIENT_ID, "code_verifier" to p.verifier,
                ),
                contentType = "application/x-www-form-urlencoded",
            )
            val creds = credsFrom(res, null)
            return LoginResult(creds["email"], creds)
        }
    }

    suspend fun fetchCodex(creds: Map<String, String>): FetchResult {
        val c = ensureFresh(creds)
        val o = httpJson("https://chatgpt.com/backend-api/wham/usage", headers = headers(c))
        val windows = mutableListOf<LimitWindow>()
        fun addWindows(rl: JsonObject?, prefix: String, namePrefix: String) {
            listOf("primary_window", "secondary_window").forEach { key ->
                val w = rl?.get(key).obj() ?: return@forEach
                val used = w["used_percent"].num()?.toFloat()
                val reset = w["reset_at"].timeMillis()
                    ?: w["reset_after_seconds"].num()?.let { now() + (it * 1000).toLong() }
                val label = windowLabel(w["limit_window_seconds"].num()?.toLong())
                windows += LimitWindow("$prefix$key", namePrefix + label, used, reset)
            }
        }
        addWindows(o["rate_limit"].obj(), "", "")
        (o["additional_rate_limits"] as? JsonArray)?.forEachIndexed { i, el ->
            val name = el.at("limit_name").str() ?: el.at("metered_feature").str() ?: str(R.string.win_extra, i + 1)
            addWindows(el.at("rate_limit").obj(), "extra${i}_", "$name · ")
        }
        o.at("code_review_rate_limit").obj()?.let { addWindows(it, "review_", "Code review · ") }
        if (windows.isEmpty()) throw Exception(str(R.string.err_codex_no_limits, o["plan_type"].str() ?: "?"))
        return FetchResult(windows, c)
    }

    /**
     * ChatGPT chat has no 5h/weekly meter. The closest thing the web app exposes is
     * per-feature counters (Deep Research, images, ...) from conversation/init.
     */
    suspend fun fetchChat(creds: Map<String, String>): FetchResult {
        val c = ensureFresh(creds)
        val offset = -TimeZone.getDefault().getOffset(now()) / 60_000
        val o = httpJson(
            "https://chatgpt.com/backend-api/conversation/init", "POST", headers = headers(c),
            body = """{"gizmo_id":null,"requested_default_model":null,"conversation_id":null,"timezone_offset_min":$offset}""",
        )
        val windows = (o["limits_progress"] as? JsonArray)?.mapIndexed { i, el ->
            val name = el.at("feature_name").str() ?: str(R.string.win_feature, i + 1)
            val remaining = el.at("remaining").num()?.toInt()
            LimitWindow(
                id = "feature_$name",
                label = name.replace('_', ' ').replaceFirstChar { it.uppercase() },
                resetsAt = el.at("reset_after").timeMillis(),
                remaining = remaining,
                // Percent is filled in by the refresher, which remembers the full allowance.
                detail = remaining?.let { str(R.string.win_left, it) },
            )
        }.orEmpty()
        return FetchResult(
            windows.ifEmpty { listOf(LimitWindow("none", str(R.string.win_no_limits), detail = str(R.string.win_no_counter))) },
            c,
        )
    }

    /** The ChatGPT web app's own subscription call; the id_token claims are the fallback. */
    suspend fun plan(c: Map<String, String>): PlanInfo {
        val account = c["account_id"]
        val sub = account?.let { catching { httpJson("https://chatgpt.com/backend-api/subscriptions?account_id=$it", headers = headers(c)) }.getOrNull() }
        val until = sub?.get("active_until").timeMillis() ?: c["sub_until"]?.let { JsonPrimitive(it).timeMillis() }
        val plan = sub?.get("plan_type").str() ?: c["plan"]
        return PlanInfo(pretty(plan), until, sub?.get("will_renew").bool())
    }

    private fun headers(c: Map<String, String>) = buildMap {
        put("Authorization", "Bearer ${c.getValue("access_token")}")
        put("User-Agent", "codex_cli_rs/0.60.0")
        put("originator", "codex_cli_rs")
        c["account_id"]?.let { put("ChatGPT-Account-Id", it) }
    }

    private suspend fun ensureFresh(c: Map<String, String>): Map<String, String> {
        val exp = c["expires_at"]?.toLongOrNull() ?: return c
        if (exp - now() > 120_000) return c
        return refreshed(c) { cur ->
            val res = httpJson(
                TOKEN_URL, "POST",
                body = buildJsonObject {
                    put("client_id", CLIENT_ID)
                    put("grant_type", "refresh_token")
                    put("refresh_token", cur.getValue("refresh_token"))
                    put("scope", "openid profile email")
                }.toString(),
            )
            credsFrom(res, cur["refresh_token"])
        }
    }

    private fun credsFrom(res: JsonObject, oldRefresh: String?): Map<String, String> {
        val access = res["access_token"].str() ?: throw Exception(str(R.string.err_no_access))
        val claims = res["id_token"].str()?.let(::jwtClaims)
        val auth = claims?.get("https://api.openai.com/auth").obj()
        // Access token is a JWT too; its exp is the real expiry.
        val exp = jwtClaims(access)?.get("exp").long()?.times(1000)
            ?: (now() + (res["expires_in"].num()?.toLong() ?: 3600) * 1000)
        return buildMap {
            put("method", "oauth")
            put("access_token", access)
            (res["refresh_token"].str() ?: oldRefresh)?.let { put("refresh_token", it) }
            put("expires_at", exp.toString())
            auth?.get("chatgpt_account_id").str()?.let { put("account_id", it) }
            auth?.get("chatgpt_plan_type").str()?.let { put("plan", it) }
            auth?.get("chatgpt_subscription_active_until").str()?.let { put("sub_until", it) }
            claims?.get("email").str()?.let { put("email", it) }
        }
    }
}

// ───────────────────────────── Google (Gemini / Antigravity) ─────────────────────────────

object Google {
    // Gemini CLI's "installed app" OAuth client, published in its open-source repo.
    // Gemini CLI's "installed app" OAuth client. Supplied at build time from secrets.properties
    // (or env GEMINI_OAUTH_CLIENT_ID / GEMINI_OAUTH_CLIENT_SECRET), not kept in source.
    private val CLIENT_ID: String = com.fameindustry.usagetracker.BuildConfig.GEMINI_OAUTH_CLIENT_ID
    private val CLIENT_SECRET: String = com.fameindustry.usagetracker.BuildConfig.GEMINI_OAUTH_CLIENT_SECRET
    private const val SCOPES = "https://www.googleapis.com/auth/cloud-platform " +
        "https://www.googleapis.com/auth/userinfo.email https://www.googleapis.com/auth/userinfo.profile"
    private const val API = "https://cloudcode-pa.googleapis.com/v1internal"

    /**
     * [awaitForeground] suspends until the app is visible again: Android cuts network access for
     * background apps on many phones, and the redirect arrives while the browser is still in front.
     */
    suspend fun login(openBrowser: (String) -> Unit, awaitForeground: suspend () -> Unit): LoginResult {
        val p = Pkce()
        LoopbackServer().use { server ->
            val redirect = "http://127.0.0.1:${server.port}/oauth2callback"
            openBrowser(
                "https://accounts.google.com/o/oauth2/v2/auth?client_id=$CLIENT_ID" +
                    "&redirect_uri=${enc(redirect)}&response_type=code&scope=${enc(SCOPES)}" +
                    "&access_type=offline&prompt=consent&state=${p.state}" +
                    "&code_challenge=${p.challenge}&code_challenge_method=S256",
            )
            val q = server.awaitRedirect()
            awaitForeground()
            q["error"]?.let { throw Exception(str(R.string.err_login_cancelled, it)) }
            if (q["state"] != p.state) throw Exception(str(R.string.err_bad_state))
            val res = httpJson(
                "https://oauth2.googleapis.com/token", "POST",
                body = form(
                    "grant_type" to "authorization_code", "code" to q.getValue("code"), "redirect_uri" to redirect,
                    "client_id" to CLIENT_ID, "client_secret" to CLIENT_SECRET, "code_verifier" to p.verifier,
                ),
                contentType = "application/x-www-form-urlencoded",
            )
            val creds = oauthCreds(res, null)
            val email = runCatching {
                httpJson(
                    "https://www.googleapis.com/oauth2/v2/userinfo",
                    headers = mapOf("Authorization" to "Bearer ${creds.getValue("access_token")}"),
                )["email"].str()
            }.getOrNull()
            return LoginResult(email, creds)
        }
    }

    /** Gemini chat (gemini.google.com) has no usage API; show the plan and say so plainly. */
    suspend fun fetchChat(creds: Map<String, String>): FetchResult {
        val c = ensureFresh(creds)
        val plan = runCatching { plan(c).plan }.getOrNull()
        return FetchResult(
            listOf(LimitWindow("chat", plan?.let { str(R.string.win_plan, it) } ?: "Gemini",
                detail = str(R.string.win_gemini_chat_detail))),
            c,
        )
    }

    suspend fun fetchGemini(creds: Map<String, String>): FetchResult {
        val c = withProject(ensureFresh(creds))
        val o = try {
            httpJson("$API:retrieveUserQuota", "POST", headers = auth(c), body = projectBody(c))
        } catch (e: HttpException) {
            if (e.code == 403 && "license" in e.body) {
                throw Exception(str(R.string.err_gemini_license))
            }
            throw e
        }
        // Several buckets per model (requests / tokens): the tightest one wins.
        val windows = (o["buckets"] as? JsonArray).orEmpty()
            .mapNotNull { b ->
                val model = b.at("modelId").str() ?: return@mapNotNull null
                val frac = b.at("remainingFraction").num() ?: return@mapNotNull null
                Triple(model, frac, b.at("resetTime").timeMillis())
            }
            .groupBy { it.first }
            .map { (model, list) ->
                val tight = list.minBy { it.second }
                LimitWindow(model, model, ((1 - tight.second) * 100).toFloat(), tight.third)
            }
            .sortedBy { it.label }
        if (windows.isEmpty()) throw Exception(str(R.string.err_google_no_quota))
        return FetchResult(windows, c)
    }

    suspend fun fetchAntigravity(creds: Map<String, String>): FetchResult {
        val c = withProject(ensureFresh(creds))
        // Antigravity talks to the "daily" deployment; the regular one serves Gemini CLI. Try both.
        var last: HttpException? = null
        for (base in listOf(API, "https://daily-cloudcode-pa.googleapis.com/v1internal")) {
            val o = try {
                httpJson(
                    "$base:fetchAvailableModels", "POST",
                    headers = auth(c) + ("User-Agent" to "antigravity/1.11.9 android/arm64"),
                    body = projectBody(c),
                )
            } catch (e: HttpException) {
                if (e.code != 403 && e.code != 404) throw e
                last = e
                continue
            }
            val windows = o["models"].obj().orEmpty().mapNotNull { (id, m) ->
                val q = m.at("quotaInfo").obj() ?: return@mapNotNull null
                val reset = q["resetTime"].timeMillis()
                // An exhausted model comes back with resetTime but no remainingFraction.
                val frac = q["remainingFraction"].num() ?: if (reset != null) 0.0 else return@mapNotNull null
                LimitWindow(id, m.at("displayName").str() ?: id, ((1 - frac) * 100).toFloat(), reset)
            }.sortedBy { it.label }
            if (windows.isEmpty()) throw Exception(str(R.string.err_ag_no_quota))
            return FetchResult(windows, c)
        }
        if (last?.code == 403) {
            throw Exception(str(R.string.err_ag_only_app))
        }
        throw last!!
    }

    /** Google only names the tier (e.g. Google AI Pro / Code Assist Standard); no billing date. */
    suspend fun plan(c: Map<String, String>): PlanInfo {
        val load = httpJson("$API:loadCodeAssist", "POST", headers = auth(c), body = """{"metadata":$METADATA}""")
        return PlanInfo(load.at("paidTier", "name").str() ?: load.at("currentTier", "name").str() ?: pretty(load.at("currentTier", "id").str()))
    }

    private fun auth(c: Map<String, String>) = mapOf("Authorization" to "Bearer ${c.getValue("access_token")}")

    private fun projectBody(c: Map<String, String>) =
        c["project"]?.let { buildJsonObject { put("project", it) }.toString() } ?: "{}"

    private const val METADATA = """{"ideType":"IDE_UNSPECIFIED","platform":"PLATFORM_UNSPECIFIED","pluginType":"GEMINI"}"""

    private fun projectOf(o: JsonObject?): String? =
        o?.get("cloudaicompanionProject")?.let { (it as? JsonPrimitive)?.content ?: it.at("id").str() }

    /**
     * Quota calls need the account's Code Assist project. Gemini CLI creates it on first run
     * (loadCodeAssist, then onboardUser for accounts that have none yet); do the same here.
     */
    private suspend fun withProject(c: Map<String, String>): Map<String, String> {
        if (c["project"] != null) return c
        val load = httpJson("$API:loadCodeAssist", "POST", headers = auth(c), body = """{"metadata":$METADATA}""")
        projectOf(load)?.let { return c + ("project" to it) }
        // Same rules as Gemini CLI's setup: an account that already has a tier but no project is a
        // Workspace/paid one that needs its own Google Cloud project; onboarding it again only earns
        // "You do not have a valid license". Only brand-new accounts get onboarded, on the free tier.
        if (load.at("currentTier", "id").str() != null) return c
        val tier = (load["allowedTiers"] as? JsonArray)?.firstOrNull { it.at("isDefault").bool() == true }.at("id").str()
            ?: "free-tier"
        // onboardUser is a long-running operation: call again until it reports done.
        repeat(8) { attempt ->
            val op = httpJson(
                "$API:onboardUser", "POST", headers = auth(c),
                body = """{"tierId":"$tier","metadata":$METADATA}""",
            )
            if (op["done"].bool() == true) {
                projectOf(op.at("response").obj())?.let { return c + ("project" to it) }
                return c
            }
            if (attempt < 7) kotlinx.coroutines.delay(3000)
        }
        return c
    }

    private suspend fun ensureFresh(c: Map<String, String>): Map<String, String> {
        val exp = c["expires_at"]?.toLongOrNull() ?: return c
        if (exp - now() > 120_000) return c
        return refreshed(c) { cur ->
            val res = httpJson(
                "https://oauth2.googleapis.com/token", "POST",
                body = form(
                    "grant_type" to "refresh_token", "refresh_token" to cur.getValue("refresh_token"),
                    "client_id" to CLIENT_ID, "client_secret" to CLIENT_SECRET,
                ),
                contentType = "application/x-www-form-urlencoded",
            )
            oauthCreds(res, cur["refresh_token"])
        }
    }
}
