package com.fameindustry.usagetracker

import androidx.annotation.StringRes
import java.util.Locale

/**
 * Text in the app's current language, usable outside Compose too (workers, notifications, errors).
 * The Application context follows the per-app language on Android 13+, and the system one before.
 */
fun str(@StringRes id: Int, vararg args: Any): String =
    // No args: plain lookup, so a literal "100%" isn't read as a format pattern.
    if (args.isEmpty()) UsageApp.app.getString(id) else UsageApp.app.getString(id, *args)

/** The language the UI is shown in, for dates and numbers. */
fun appLocale(): Locale = UsageApp.app.resources.configuration.locales[0] ?: Locale.getDefault()
