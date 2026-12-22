package com.onetapmanager.app.web

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.provider.MediaStore
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import androidx.activity.ComponentActivity
import androidx.activity.result.ActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.FileProvider
import java.io.File

/** Answers the page's file buttons: files, several files, and the camera for photos. */
class FilePicker(private val activity: ComponentActivity) {

    private var waiting: ValueCallback<Array<Uri>>? = null
    private var photo: File? = null
    private val picker =
        activity.registerForActivityResult(ActivityResultContracts.StartActivityForResult(), ::finish)

    fun open(callback: ValueCallback<Array<Uri>>, params: WebChromeClient.FileChooserParams): Boolean {
        waiting?.onReceiveValue(null)      // the page may only wait for one picker at a time
        waiting = callback
        val types = params.acceptTypes.flatMap { it.split(",") }.map { it.trim() }.filter { it.isNotEmpty() }

        val files = Intent(Intent.ACTION_GET_CONTENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            // File managers disagree about what a .csv is, so an extension never hides a file.
            if (types.isNotEmpty() && types.none { it.startsWith(".") }) {
                putExtra(Intent.EXTRA_MIME_TYPES, types.toTypedArray())
            }
            putExtra(Intent.EXTRA_ALLOW_MULTIPLE, params.mode == WebChromeClient.FileChooserParams.MODE_OPEN_MULTIPLE)
        }
        val chooser = Intent.createChooser(files, params.title)
        if (types.any { it.startsWith("image/") }) {
            chooser.putExtra(Intent.EXTRA_INITIAL_INTENTS, arrayOf(camera()))
        }
        return try {
            picker.launch(chooser)
            true
        } catch (_: ActivityNotFoundException) {
            waiting = null
            false
        }
    }

    private fun camera(): Intent {
        val dir = File(activity.cacheDir, "photos").apply { mkdirs() }
        val file = File(dir, "photo-${System.currentTimeMillis()}.jpg").also { photo = it }
        val uri = FileProvider.getUriForFile(activity, "${activity.packageName}.files", file)
        return Intent(MediaStore.ACTION_IMAGE_CAPTURE)
            .putExtra(MediaStore.EXTRA_OUTPUT, uri)
            .addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
    }

    private fun finish(result: ActivityResult) {
        val taken = photo?.takeIf { it.length() > 0 }
        val picked = mutableListOf<Uri>()
        if (result.resultCode == Activity.RESULT_OK) {
            val several = result.data?.clipData
            if (several != null) {
                for (i in 0 until several.itemCount) picked += several.getItemAt(i).uri
            } else {
                result.data?.data?.let { picked += it }
            }
            if (picked.isEmpty() && taken != null) {
                picked += FileProvider.getUriForFile(activity, "${activity.packageName}.files", taken)
            }
        }
        waiting?.onReceiveValue(picked.toTypedArray().ifEmpty { null })
        waiting = null
        photo = null
    }
}
