package com.onetapmanager.app.worker

import android.content.Context
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.onetapmanager.app.web.PhoneServer
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONException
import org.json.JSONObject

/**
 * Every 15 minutes: has somebody ordered in the seller's shop?
 *
 * Only asks, and shows a notification. It does not start Python, which would take many
 * seconds and much battery each time. The order comes into the app when the app is opened.
 */
class ShopOrdersWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val context = applicationContext
        val address = PhoneServer.textAsset(context.assets, "supabase.txt")
        val token = OrderNotice.account(context)?.optString("token").orEmpty()
        if (address.isNotEmpty() && token.isNotEmpty() && OrderNotice.shopIsOpen(context) && OrderNotice.mayShow(context)) {
            try {
                showNew(waiting(address, token))
            } catch (e: IOException) {
                Log.w("OneTapManager", "Could not ask for new orders", e)
            } catch (e: JSONException) {
                Log.w("OneTapManager", "Could not read the new orders", e)
            }
        }
        Result.success()          // it runs again in 15 minutes either way
    }

    private fun showNew(answer: JSONObject) {
        val orders = answer.getJSONArray("orders")
        for (i in orders.length() - 1 downTo 0) {        // oldest first
            val order = orders.getJSONObject(i)
            val total = "%s%,.0f".format(order.getString("symbol"), order.getDouble("total"))
            OrderNotice.show(applicationContext, order.getString("no"), order.getString("name"), total)
        }
    }

    private fun waiting(address: String, token: String): JSONObject {
        val ask = URL("$address/functions/v1/phone?op=shop_waiting").openConnection() as HttpURLConnection
        try {
            ask.connectTimeout = 15_000
            ask.readTimeout = 15_000
            ask.requestMethod = "POST"
            ask.doOutput = true
            ask.setRequestProperty("content-type", "application/json")
            ask.setRequestProperty("x-otm-token", token)
            ask.outputStream.use { it.write("{}".toByteArray()) }
            if (ask.responseCode != 200) throw IOException("The database answered ${ask.responseCode}")
            return JSONObject(ask.inputStream.bufferedReader().use { it.readText() })
        } finally {
            ask.disconnect()
        }
    }
}
