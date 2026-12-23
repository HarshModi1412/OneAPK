package com.onetapmanager.app

import android.Manifest
import android.annotation.SuppressLint
import android.app.Dialog
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.os.Message
import android.util.Base64
import android.util.Log
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.webkit.RenderProcessGoneDetail
import android.webkit.URLUtil
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.addCallback
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import com.chaquo.python.PyException
import com.onetapmanager.app.web.Downloads
import com.onetapmanager.app.web.FilePicker
import com.onetapmanager.app.web.PageHelper
import com.onetapmanager.app.web.PhoneServer
import com.onetapmanager.app.web.StartScreen
import com.onetapmanager.app.worker.OrderNotice
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Shows the real One Tap Manager web app, served by its own backend on this phone. */
class MainActivity : ComponentActivity() {

    private lateinit var root: FrameLayout
    private lateinit var web: WebView
    private lateinit var startScreen: StartScreen
    private val filePicker = FilePicker(this)
    private var popup: Dialog? = null
    private val askToNotify = registerForActivityResult(ActivityResultContracts.RequestPermission()) {}
    private var askedToNotify = false

    /** False when this phone's WebView is too old to tell the page about the status bar. */
    private var pageHandlesBars = true
    private var bars = Insets.NONE
    private var keyboard = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        val dark = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK ==
            Configuration.UI_MODE_NIGHT_YES
        root = FrameLayout(this)
        web = newWebView(MainPage()).apply { webChromeClient = Chrome() }
        startScreen = StartScreen(this, dark) { openApp(PhoneServer.HOME) }
        root.addView(web, MATCH_PARENT, MATCH_PARENT)
        root.addView(startScreen, MATCH_PARENT, MATCH_PARENT)
        setContentView(root)
        applyTheme(dark)

        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            keyboard = insets.getInsets(WindowInsetsCompat.Type.ime()).bottom
            layoutPage()
            insets
        }
        onBackPressedDispatcher.addCallback(this) {
            if (web.canGoBack()) web.goBack() else moveTaskToBack(true)
        }
        openApp(savedInstanceState?.getString(PAGE) ?: PhoneServer.HOME)
    }

    private fun openApp(page: String) {
        startScreen.showProgress()
        lifecycleScope.launch {
            try {
                withContext(Dispatchers.IO) { PhoneServer.start(applicationContext) }
                web.loadUrl(page)
            } catch (e: PyException) {
                Log.e(TAG, "The backend did not start", e)
                startScreen.showError(e.message?.substringAfter(": ") ?: "One Tap Manager could not start.")
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        web.url?.takeIf { PhoneServer.isOurs(Uri.parse(it)) }?.let { outState.putString(PAGE, it) }
    }

    override fun onPause() {
        web.onPause()
        super.onPause()
    }

    override fun onResume() {
        super.onResume()
        web.onResume()
        // Once there is a shop, not at first launch: then it is clear what it is for.
        if (!askedToNotify && !OrderNotice.mayShow(this) && OrderNotice.shopIsOpen(this)) {
            askedToNotify = true
            askToNotify.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    override fun onDestroy() {
        popup?.dismiss()
        root.removeView(web)
        web.destroy()
        super.onDestroy()
    }

    // -- Layout and theme ---------------------------------------------------

    /**
     * ios.css draws its bars under the clock and the gesture line and keeps its
     * content clear of them with env(safe-area-inset-*). When the page cannot
     * see those insets, the page is moved clear of the bars instead.
     */
    private fun layoutPage() {
        if (pageHandlesBars) root.setPadding(0, 0, 0, keyboard)
        else root.setPadding(bars.left, bars.top, bars.right, maxOf(bars.bottom, keyboard))
    }

    private fun checkBars() {
        if (bars.top == 0) return
        web.evaluateJavascript(
            """(function () {
                 var d = document.createElement("div");
                 d.style.cssText = "position:fixed;top:0;visibility:hidden;height:env(safe-area-inset-top,0px)";
                 document.body.appendChild(d);
                 var h = d.offsetHeight; d.remove(); return h;
               })()"""
        ) { height ->
            if (height == "0") {
                pageHandlesBars = false
                layoutPage()
            }
        }
    }

    private fun applyTheme(dark: Boolean) {
        root.setBackgroundColor(StartScreen.pageColour(dark))
        WindowCompat.getInsetsController(window, root).apply {
            isAppearanceLightStatusBars = !dark
            isAppearanceLightNavigationBars = !dark
        }
    }

    // -- The page -----------------------------------------------------------

    @SuppressLint("SetJavaScriptEnabled")   // it is our own page
    private fun newWebView(client: WebViewClient): WebView = WebView(this).apply {
        settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true         // sign-in, theme and saved screens
            useWideViewPort = true           // obey the page's viewport tag, as a browser does
            loadWithOverviewMode = true
            setSupportMultipleWindows(true)
            javaScriptCanOpenWindowsAutomatically = true
            allowFileAccess = false
            allowContentAccess = false
        }
        setBackgroundColor(Color.TRANSPARENT)
        webViewClient = client
        setDownloadListener { url, _, disposition, mime, _ -> download(url, disposition, mime) }
    }.also { view ->
        PageHelper.attach(
            view,
            onTheme = { dark -> if (view === web) applyTheme(dark) },
            onSave = { name, mime, base64 ->
                saveInBackground { Downloads.save(this, name, mime, Base64.decode(base64, Base64.DEFAULT).inputStream()) }
            })
    }

    private inner class MainPage : WebViewClient() {
        private var loadFailed = false

        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            if (!request.isForMainFrame || PhoneServer.isOurs(request.url)) return false
            openOutside(request.url)
            return true
        }

        override fun onPageFinished(view: WebView, url: String) {
            if (startScreen.isShown && !loadFailed) {
                checkBars()
                startScreen.visibility = View.GONE
            }
        }

        override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
            loadFailed = false
        }

        override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
            if (!request.isForMainFrame) return
            loadFailed = true
            startScreen.showError("One Tap Manager did not answer. Try again.")
        }

        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
            recreate()
            return true
        }
    }

    private inner class Chrome : WebChromeClient() {
        override fun onShowFileChooser(
            view: WebView, callback: ValueCallback<Array<Uri>>, params: FileChooserParams
        ): Boolean = filePicker.open(callback, params)

        /** A link that opens a new tab, or a sign-in window that reports back to the page. */
        override fun onCreateWindow(view: WebView, isDialog: Boolean, isUserGesture: Boolean, result: Message): Boolean {
            val child = newWebView(NewWindow(keepInside = isDialog))
            child.webChromeClient = object : WebChromeClient() {
                override fun onCloseWindow(window: WebView) { popup?.dismiss() }
                override fun onShowFileChooser(
                    view: WebView, callback: ValueCallback<Array<Uri>>, params: FileChooserParams
                ): Boolean = filePicker.open(callback, params)
            }
            (result.obj as WebView.WebViewTransport).webView = child
            result.sendToTarget()
            return true
        }
    }

    /** Our own pages open over the app; everything else goes to the phone's browser or app. */
    private inner class NewWindow(private val keepInside: Boolean) : WebViewClient() {
        private var placed = false

        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
            request.isForMainFrame && place(view, request.url)

        override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
            if (url != "about:blank" && place(view, Uri.parse(url))) view.stopLoading()
        }

        /** True when the address was sent outside. */
        private fun place(view: WebView, uri: Uri): Boolean {
            val isWebPage = uri.scheme == "http" || uri.scheme == "https"
            if (PhoneServer.isOurs(uri) || (keepInside && isWebPage)) {
                if (!placed) showPopup(view)
                placed = true
                return false
            }
            openOutside(uri)
            if (!placed) root.post { view.destroy() }
            return true
        }
    }

    private fun showPopup(child: WebView) {
        popup?.dismiss()
        val frame = FrameLayout(this).apply {
            fitsSystemWindows = true
            addView(child, MATCH_PARENT, MATCH_PARENT)
        }
        popup = object : Dialog(this, R.style.Theme_OneTapManager) {
            @Deprecated("Deprecated in Java")
            override fun onBackPressed() {
                if (child.canGoBack()) child.goBack() else dismiss()
            }
        }.apply {
            setContentView(frame)
            setOnDismissListener {
                frame.removeView(child)
                child.destroy()
                if (popup === it) popup = null
            }
            show()
        }
    }

    private fun openOutside(uri: Uri) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, uri).addCategory(Intent.CATEGORY_BROWSABLE))
        } catch (_: ActivityNotFoundException) {
            toast("No app on this phone can open that link.")
        }
    }

    // -- Downloads ----------------------------------------------------------

    private fun download(url: String, disposition: String?, mime: String?) {
        if (!PhoneServer.isOurs(Uri.parse(url))) return openOutside(Uri.parse(url))
        val name = URLUtil.guessFileName(url, disposition, mime)
        saveInBackground { Downloads.saveFromServer(this, url, name, mime.orEmpty()) }
    }

    private fun saveInBackground(save: () -> String) {
        lifecycleScope.launch {
            toast(withContext(Dispatchers.IO) {
                try {
                    save()
                } catch (e: IOException) {
                    Log.e(TAG, "Download failed", e)
                    "Could not save that file."
                }
            })
        }
    }

    private fun toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_LONG).show()

    private companion object {
        const val TAG = "OneTapManager"
        const val PAGE = "page"
    }
}
