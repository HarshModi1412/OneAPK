package com.onetapmanager.app

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import com.chaquo.python.Python
import com.chaquo.python.android.AndroidPlatform
import com.onetapmanager.app.worker.WorkScheduler

class OneTapApp : Application() {

    override fun onCreate() {
        super.onCreate()

        if (!Python.isStarted()) {
            Python.start(AndroidPlatform(this))
        }

        createNotificationChannel()
        WorkScheduler.scheduleDailyRefresh(this)
        WorkScheduler.scheduleShopOrders(this)
    }

    private fun createNotificationChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Daily Updates",
            NotificationManager.IMPORTANCE_DEFAULT
        ).apply {
            description = "Morning refresh notifications"
        }
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(channel)
    }

    companion object {
        const val CHANNEL_ID = "daily_refresh"
    }
}
