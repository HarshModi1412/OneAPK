package com.onetapmanager.app.web

import android.content.Context
import android.content.res.AssetManager
import android.net.Uri
import android.webkit.CookieManager
import com.chaquo.python.PyObject
import com.chaquo.python.Python
import java.io.FileNotFoundException

/** The web app's own backend, running inside this app. See python/phone_server.py. */
object PhoneServer {
    const val ORIGIN = "http://127.0.0.1:8765"
    const val HOME = "$ORIGIN/smart"

    fun isOurs(uri: Uri): Boolean =
        uri.scheme == "http" && uri.host == "127.0.0.1" && uri.port == 8765

    /** Slow the first time. Never call these on the main thread. */
    fun start(context: Context) {
        val key = module(context).callAttr("start", context.filesDir.absolutePath).toString()
        CookieManager.getInstance().setCookie(ORIGIN, "otm_shell=$key; Path=/; HttpOnly; SameSite=Lax")
    }

    fun runScheduledJobs(context: Context) {
        module(context).callAttr("run_scheduled_jobs", context.filesDir.absolutePath)
    }

    fun signedInEmail(context: Context): String =
        module(context).callAttr("signed_in_email", context.filesDir.absolutePath).toString()

    private fun module(context: Context): PyObject =
        Python.getInstance().getModule("phone_server").also {
            it.put("SUPABASE_PROJECT", textAsset(context.assets, "supabase.txt"))
        }

    /** A small text file inside the APK, or "" when this APK does not have it. */
    fun textAsset(assets: AssetManager, name: String): String = try {
        assets.open(name).bufferedReader().use { it.readText().trim() }
    } catch (e: FileNotFoundException) {
        ""
    }
}
