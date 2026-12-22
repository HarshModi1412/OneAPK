package com.onetapmanager.app.web

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.webkit.CookieManager
import android.webkit.MimeTypeMap
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL

/** Saves files where the seller will look for them: the phone's Downloads. */
object Downloads {

    /** Returns where the file went, in words. Throws IOException when it could not be saved. */
    fun save(context: Context, name: String, mime: String, data: InputStream): String {
        val safeName = name.replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "_").trim('.', ' ').ifEmpty { "download" }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            // Older Android needs a storage permission for the shared folder; the app's own one does not.
            val dir = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
                ?: throw IOException("No storage")
            File(dir, safeName).outputStream().use { data.copyTo(it) }
            return "Saved $safeName in Android/data/${context.packageName}"
        }
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, safeName)
            put(MediaStore.Downloads.MIME_TYPE, mime.substringBefore(';').ifBlank { mimeFor(safeName) })
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val store = context.contentResolver
        val uri = store.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: throw IOException("No storage")
        try {
            (store.openOutputStream(uri) ?: throw IOException("No storage")).use { data.copyTo(it) }
        } catch (e: IOException) {
            store.delete(uri, null, null)
            throw e
        }
        store.update(uri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
        return "Saved $safeName to Downloads"
    }

    /** A file served by our own backend. The phone's download service cannot reach it: it has no key. */
    fun saveFromServer(context: Context, url: String, name: String, mime: String): String {
        val connection = URL(url).openConnection() as HttpURLConnection
        try {
            connection.setRequestProperty("Cookie", CookieManager.getInstance().getCookie(url).orEmpty())
            if (connection.responseCode != HttpURLConnection.HTTP_OK) {
                throw IOException("The file answered ${connection.responseCode}")
            }
            return connection.inputStream.use { save(context, name, mime, it) }
        } finally {
            connection.disconnect()
        }
    }

    private fun mimeFor(name: String): String =
        MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase())
            ?: "application/octet-stream"
}
