package com.onetapmanager.app.worker

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.onetapmanager.app.MainActivity
import java.io.File
import java.io.IOException
import org.json.JSONException
import org.json.JSONObject

/** The "New order" notification. Python shows it while the app runs, ShopOrdersWorker while it does not. */
object OrderNotice {
    private const val CHANNEL = "new_orders"
    private const val REMEMBERED = 200

    /** True when this phone's seller has a shop on the internet. phone_shop.py writes the file. */
    fun shopIsOpen(context: Context): Boolean =
        read(context, "shop.json")?.optBoolean("open") == true && account(context) != null

    /** Who is signed in: {"email", "token"}, or null. */
    fun account(context: Context): JSONObject? = read(context, "account.json")

    fun mayShow(context: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU || ContextCompat.checkSelfPermission(
            context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    /** Shows each order once, whoever finds it first. */
    @Synchronized
    @SuppressLint("MissingPermission")   // mayShow() is the check
    fun show(context: Context, number: String, customer: String, total: String) {
        if (!mayShow(context)) return
        val order = "${account(context)?.optString("email")}/$number"
        val prefs = context.getSharedPreferences("order_notices", Context.MODE_PRIVATE)
        val shown = prefs.getString("shown", "").orEmpty().split("\n")
        if (order in shown) return
        prefs.edit().putString("shown", (shown + order).takeLast(REMEMBERED).joinToString("\n")).apply()

        context.getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, "New orders", NotificationManager.IMPORTANCE_HIGH)
        )
        val open = PendingIntent.getActivity(
            context, 0,
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE
        )
        NotificationManagerCompat.from(context).notify(
            order.hashCode(),
            NotificationCompat.Builder(context, CHANNEL)
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentTitle("New order: $total")
                .setContentText("$customer, $number")
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setContentIntent(open)
                .setAutoCancel(true)
                .build()
        )
    }

    private fun read(context: Context, name: String): JSONObject? = try {
        JSONObject(File(context.filesDir, name).readText())
    } catch (e: IOException) {      // not there yet
        null
    } catch (e: JSONException) {    // being replaced or damaged: phone_*.py writes it again
        null
    }
}
