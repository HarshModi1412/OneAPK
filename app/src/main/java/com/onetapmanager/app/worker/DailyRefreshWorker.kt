package com.onetapmanager.app.worker

import android.Manifest
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.chaquo.python.PyException
import com.onetapmanager.app.MainActivity
import com.onetapmanager.app.OneTapApp
import com.onetapmanager.app.bridge.PythonBridge
import com.onetapmanager.app.web.PhoneServer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class DailyRefreshWorker(
    context: Context,
    params: WorkerParameters
) : CoroutineWorker(context, params) {

    /** The website's scheduled job (publishing, planning, win-back), then today's most urgent item. */
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        try {
            PhoneServer.start(applicationContext)
            PhoneServer.runScheduledJobs(applicationContext)
            val email = PhoneServer.signedInEmail(applicationContext)
            if (email.isNotEmpty()) {
                PythonBridge.todayBuild(email, 4).firstOrNull { it.severity == "urgent" }
                    ?.let { postNotification(it.title, it.detail) }
            }
            Result.success()
        } catch (e: PyException) {
            Log.e("OneTapManager", "The daily job failed", e)
            Result.retry()
        }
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
