package com.onetapmanager.app.worker

import android.Manifest
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.onetapmanager.app.MainActivity
import com.onetapmanager.app.OneTapApp
import com.onetapmanager.app.bridge.PythonBridge
import com.onetapmanager.app.data.PrefsStore

class DailyRefreshWorker(
    context: Context,
    params: WorkerParameters
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val prefs = PrefsStore(applicationContext)
        val email = prefs.getEmail() ?: return Result.success()

        try {
            PythonBridge.syncConnectors(email)
        } catch (_: Exception) {
            // connector sync is best-effort
        }

        try {
            val items = PythonBridge.todayBuild(email, 4)
            val urgent = items.firstOrNull { it.severity == "urgent" }
            if (urgent != null) {
                postNotification(urgent.title, urgent.detail)
            }
        } catch (_: Exception) {
            return Result.retry()
        }

        return Result.success()
    }

    private fun postNotification(title: String, body: String) {
        if (ContextCompat.checkSelfPermission(
                applicationContext, Manifest.permission.POST_NOTIFICATIONS
            ) != PackageManager.PERMISSION_GRANTED
        ) return

        val intent = Intent(applicationContext, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
        }
        val pending = PendingIntent.getActivity(
            applicationContext, 0, intent, PendingIntent.FLAG_IMMUTABLE
        )

        val notification = NotificationCompat.Builder(applicationContext, OneTapApp.CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(title)
            .setContentText(body)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setContentIntent(pending)
            .setAutoCancel(true)
            .build()

        NotificationManagerCompat.from(applicationContext).notify(1001, notification)
    }
}
