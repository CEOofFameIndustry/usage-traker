package com.fameindustry.usagetracker

import android.app.Application
import com.fameindustry.usagetracker.data.Store
import com.fameindustry.usagetracker.work.Background
import com.fameindustry.usagetracker.work.Notifier
import com.fameindustry.usagetracker.work.ResetAlarms

class UsageApp : Application() {
    companion object {
        lateinit var app: UsageApp
            private set
    }

    override fun onCreate() {
        super.onCreate()
        app = this
        Store.init(this)
        Notifier.createChannel(this)
        Background.schedulePeriodic(this, Store.state.value.settings.refreshMinutes)
        ResetAlarms.rescheduleAll(this)
    }
}
