package com.onetapmanager.app.web

import android.webkit.WebView
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import org.json.JSONObject

/**
 * Two things a phone browser does for a page that a WebView does not: saving a
 * file the page builds itself, and matching the status bar to the page's theme.
 *
 * The page's own files are not touched. The script below is added as the page
 * opens, and only on our own address.
 */
object PageHelper {

    fun attach(web: WebView, onTheme: (dark: Boolean) -> Unit, onSave: (name: String, mime: String, base64: String) -> Unit) {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER) ||
            !WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)
        ) return
        val ours = setOf(PhoneServer.ORIGIN)
        WebViewCompat.addWebMessageListener(web, "OTMPhone", ours) { _, message, _, _, _ ->
            val m = JSONObject(message.data ?: return@addWebMessageListener)
            when (m.optString("type")) {
                "theme" -> onTheme(m.optString("value") == "dark")
                "save" -> onSave(m.optString("name"), m.optString("mime"), m.optString("data"))
            }
        }
        WebViewCompat.addDocumentStartJavaScript(web, SCRIPT, ours)
    }

    // The page removes a download's address the moment it has clicked the link
    // (smart.js, download()), so the file itself is held on to when it is made.
    private const val SCRIPT = """
(function () {
  var phone = window.OTMPhone;
  if (!phone) return;

  var files = new Map();
  var make = URL.createObjectURL, drop = URL.revokeObjectURL;
  URL.createObjectURL = function (thing) {
    var url = make.call(URL, thing);
    if (thing instanceof Blob) files.set(url, thing);
    return url;
  };
  URL.revokeObjectURL = function (url) { files.delete(url); drop.call(URL, url); };

  function save(link) {
    var file = files.get(link.href), name = link.download || "download";
    if (!file) return false;
    var reader = new FileReader();
    reader.onload = function () {
      phone.postMessage(JSON.stringify({ type: "save", name: name, mime: file.type,
        data: String(reader.result).split(",")[1] || "" }));
    };
    reader.readAsDataURL(file);
    return true;
  }
  var click = HTMLAnchorElement.prototype.click;
  HTMLAnchorElement.prototype.click = function () {
    if (!(this.hasAttribute("download") && save(this))) click.call(this);
  };
  document.addEventListener("click", function (e) {
    var link = e.target instanceof Element && e.target.closest("a[download]");
    if (link && save(link)) e.preventDefault();
  }, true);

  if (window.top !== window) return;
  function theme() {
    phone.postMessage(JSON.stringify({ type: "theme",
      value: document.documentElement.getAttribute("data-theme") || "light" }));
  }
  new MutationObserver(theme).observe(document,
    { subtree: true, attributes: true, attributeFilter: ["data-theme"] });
})();
"""
}
