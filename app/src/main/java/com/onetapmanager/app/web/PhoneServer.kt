package com.onetapmanager.app.web

import android.content.Context
import android.net.Uri
import android.webkit.CookieManager
import com.chaquo.python.PyObject
import com.chaquo.python.Python

/** The web app's own backend, running inside this app. See python/phone_server.py. */
object PhoneServer {
    const val ORIGIN = "http://127.0.0.1:8765"
    const val HOME = "$ORIGIN/smart"

    fun isOurs(uri: Uri): Boolean =
        uri.scheme == "http" && uri.host == "127.0.0.1" && uri.port == 8765

    /** Slow the first time. Never call these on the main thread. */
    fun start(context: Context) {
        val key = module().callAttr("start", context.filesDir.absolutePath).toString()
        CookieManager.getInstance().setCookie(ORIGIN, "otm_shell=$key; Path=/; HttpOnly; SameSite=Lax")
    }

    fun runScheduledJobs(context: Context) {
        module().callAttr("run_scheduled_jobs", context.filesDir.absolutePath)
    }

    fun signedInEmail(context: Context): String =
        module().callAttr("signed_in_email", context.filesDir.absolutePath).toString()

    private fun module(): PyObject = Python.getInstance().getModule("phone_server")
}
