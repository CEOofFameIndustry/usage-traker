package com.fameindustry.usagetracker.data

import com.fameindustry.usagetracker.R
import com.fameindustry.usagetracker.str
import android.content.Context
import android.os.Build
import com.fameindustry.usagetracker.net.LoginResult
import com.fameindustry.usagetracker.work.Refresher
import java.util.UUID

/** Account-level actions the UI calls. */
object Accounts {
    fun add(kind: ProviderKind, name: String, login: LoginResult): Account {
        val acc = Account(
            id = UUID.randomUUID().toString(),
            kind = kind,
            name = name.ifBlank { listOfNotNull(kind.title, login.identity).joinToString(" · ") },
            identity = login.identity,
            creds = login.creds,
        )
        Store.update { it.copy(accounts = it.accounts + acc) }
        val device = "${Build.MANUFACTURER.replaceFirstChar { it.uppercase() }} ${Build.MODEL} · Android ${Build.VERSION.RELEASE}"
        Store.log(LogType.LOGIN, acc, login.identity?.let { str(R.string.log_login_as, kind.title, it) } ?: str(R.string.log_login, kind.title), device)
        return acc
    }

    fun rename(id: String, name: String) = Store.updateAccount(id) { it.copy(name = name.trim()) }

    fun setNotify(id: String, on: Boolean) = Store.updateAccount(id) { it.copy(notifyOnReset = on) }

    fun remove(ctx: Context, id: String) {
        Store.account(id)?.let { Refresher.cancelFor(ctx, it) }
        Store.update { s -> s.copy(accounts = s.accounts.filterNot { it.id == id }, usage = s.usage.filterNot { it.accountId == id }) }
    }

    /** Puts accounts in the order of [ids]; anything not listed keeps its place at the end. */
    fun reorder(ids: List<String>) = Store.update { s ->
        s.copy(accounts = s.accounts.sortedBy { a -> ids.indexOf(a.id).let { if (it < 0) Int.MAX_VALUE else it } })
    }
}
