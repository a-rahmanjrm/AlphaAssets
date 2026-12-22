package com.alphaassets.wfa

import android.Manifest
import android.annotation.SuppressLint
import android.app.DownloadManager
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.Settings
import android.text.TextUtils
import android.view.View
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.URLUtil
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.ProgressBar
import android.widget.Toast
import androidx.activity.addCallback
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import androidx.core.view.WindowCompat
import androidx.core.view.isVisible
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import org.json.JSONObject

/** Full-screen WebView showing the AlphaAssets web app served by the user's Flask server. */
class MainActivity : AppCompatActivity() {
    private lateinit var root: View
    private lateinit var web: WebView
    private lateinit var swipe: SwipeRefreshLayout
    private lateinit var progress: ProgressBar
    private lateinit var server: Uri

    /** URL that failed to load while the offline page is shown; null otherwise. */
    private var failedUrl: String? = null

    /** Drop the offline page from history once the retried page has loaded. */
    private var clearHistoryOnLoad = false

    /** True while one of the web app's `.modal-overlay` sheets is open (reported by [PageBridge]). */
    @Volatile private var modalOpen = false

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)

        val saved = ServerPrefs.get(this)
        if (saved == null) {
            startActivity(Intent(this, SetupActivity::class.java))
            finish()
            return
        }
        server = Uri.parse(saved)

        setContentView(R.layout.activity_main)
        root = findViewById(R.id.root)
        web = findViewById(R.id.web)
        swipe = findViewById(R.id.swipe)
        progress = findViewById(R.id.progress)
        padForSystemBars(root)

        with(web.settings) {
            javaScriptEnabled = true
            domStorageEnabled = true // form drafts use localStorage
            setSupportZoom(false)
            userAgentString = "$userAgentString AlphaAssetsAndroid/${BuildConfig.VERSION_NAME}"
        }
        CookieManager.getInstance().setAcceptCookie(true)
        web.addJavascriptInterface(PageBridge(), "AlphaAssetsApp")
        web.webViewClient = Client()
        web.webChromeClient = object : WebChromeClient() {
            // Default WebChromeClient behaviour already shows native alert/confirm dialogs.
            override fun onProgressChanged(view: WebView, newProgress: Int) {
                progress.progress = newProgress
                progress.isVisible = newProgress < 100 && !swipe.isRefreshing
            }
        }
        web.setDownloadListener { url, userAgent, contentDisposition, mimeType, _ ->
            download(url, userAgent, contentDisposition, mimeType)
        }

        swipe.setColorSchemeResources(R.color.brand_accent)
        swipe.setOnChildScrollUpCallback { _, _ -> modalOpen || web.scrollY > 0 }
        swipe.setOnRefreshListener { if (failedUrl != null) retry() else web.reload() }

        onBackPressedDispatcher.addCallback(this) {
            when {
                modalOpen -> web.evaluateJavascript(CLOSE_MODALS_JS, null)
                failedUrl == null && web.canGoBack() -> web.goBack()
                else -> moveTaskToBack(true)
            }
        }

        val page = pageFromNote(intent)
        if (page != null) {
            web.loadUrl("$server/$page")
        } else if (savedInstanceState == null || web.restoreState(savedInstanceState) == null) {
            web.loadUrl(homeUrl())
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        val page = pageFromNote(intent)
        if (::web.isInitialized && page != null) web.loadUrl("$server/$page")
    }

    /** The page a tapped notification (Bank SMS or an alert) opens, or null. */
    private fun pageFromNote(intent: Intent?): String? =
        intent?.data?.takeIf { it.scheme == "alphaassets" }?.host?.takeIf { it == "bank-sms" || it == "alerts" }

    @Deprecated("Deprecated in Java")
    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != SMS_PERMISSION_REQUEST) return
        if (!SmsLink.canReadSms(this) &&
            !ActivityCompat.shouldShowRequestPermissionRationale(this, Manifest.permission.RECEIVE_SMS)
        ) {
            // Denied for good: Android won't ask again, so open the app's settings.
            Toast.makeText(this, R.string.sms_permission_settings, Toast.LENGTH_LONG).show()
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
        }
        tellPage()
    }

    private fun askSmsPermission() {
        val wanted = mutableListOf(Manifest.permission.RECEIVE_SMS, Manifest.permission.READ_SMS)
        if (Build.VERSION.SDK_INT >= 33) wanted += Manifest.permission.POST_NOTIFICATIONS
        val missing = wanted.filter { ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isEmpty()) tellPage() else ActivityCompat.requestPermissions(this, missing.toTypedArray(), SMS_PERMISSION_REQUEST)
    }

    /** Lets the Bank SMS page redraw its "This phone" panel. */
    private fun tellPage() {
        if (::web.isInitialized && !isDestroyed) web.evaluateJavascript("window.onPhoneSms && window.onPhoneSms()", null)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        if (::web.isInitialized) web.saveState(outState)
    }

    override fun onResume() {
        super.onResume()
        if (::web.isInitialized) web.onResume()
        if (SmsLink.queuedCount(this) > 0) {
            val app = applicationContext
            Thread { SmsLink.flush(app); runOnUiThread { tellPage() } }.start()
        }
    }

    override fun onPause() {
        if (::web.isInitialized) web.onPause()
        CookieManager.getInstance().flush() // keep the login session across app restarts
        super.onPause()
    }

    override fun onDestroy() {
        if (::web.isInitialized) web.destroy()
        super.onDestroy()
    }

    private fun homeUrl() = "$server/"

    private fun isOwnServer(url: Uri) =
        url.scheme == server.scheme && url.host == server.host && url.port == server.port

    private fun showOffline(url: String) {
        failedUrl = url
        val html = assets.open("offline.html").bufferedReader().use { it.readText() }
            .replace("{{server}}", TextUtils.htmlEncode(server.toString()))
        web.loadDataWithBaseURL(null, html, "text/html", "utf-8", null)
    }

    private fun retry() {
        val url = failedUrl ?: homeUrl()
        failedUrl = null
        clearHistoryOnLoad = true
        web.loadUrl(url)
    }

    private fun openSetup() {
        startActivity(Intent(this, SetupActivity::class.java))
    }

    private fun applyThemeColor(value: String) {
        val color = runCatching { Color.parseColor(value.trim()) }.getOrNull() ?: return
        root.setBackgroundColor(color)
        val light = ColorUtils.calculateLuminance(color) > 0.4
        WindowCompat.getInsetsController(window, root).apply {
            isAppearanceLightStatusBars = light
            isAppearanceLightNavigationBars = light
        }
    }

    private fun download(url: String, userAgent: String, contentDisposition: String?, mimeType: String?) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE)
            != PackageManager.PERMISSION_GRANTED
        ) {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.WRITE_EXTERNAL_STORAGE), 1)
            Toast.makeText(this, R.string.download_permission, Toast.LENGTH_LONG).show()
            return
        }
        val name = URLUtil.guessFileName(url, contentDisposition, mimeType)
        val request = DownloadManager.Request(Uri.parse(url)).apply {
            // CSV exports require the logged-in session cookie.
            CookieManager.getInstance().getCookie(url)?.let { addRequestHeader("Cookie", it) }
            addRequestHeader("User-Agent", userAgent)
            setMimeType(mimeType)
            setTitle(name)
            setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
            setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, name)
        }
        getSystemService(DownloadManager::class.java).enqueue(request)
        Toast.makeText(this, getString(R.string.download_started, name), Toast.LENGTH_SHORT).show()
    }

    private inner class Client : WebViewClient() {
        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            val url = request.url
            when {
                url.scheme == "alphaassets" -> when (url.host) {
                    "retry" -> retry()
                    "setup" -> openSetup()
                }
                isOwnServer(url) -> return false
                else -> try {
                    startActivity(Intent(Intent.ACTION_VIEW, url))
                } catch (_: ActivityNotFoundException) {
                }
            }
            return true
        }

        override fun onPageFinished(view: WebView, url: String) {
            swipe.isRefreshing = false
            if (clearHistoryOnLoad && failedUrl == null) {
                clearHistoryOnLoad = false
                view.clearHistory()
            }
            view.evaluateJavascript(PAGE_HOOK_JS, null)
        }

        override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
            if (request.isForMainFrame) showOffline(request.url.toString())
        }
    }

    /** Called from [PAGE_HOOK_JS] whenever the page's theme colour or open modal changes. */
    private inner class PageBridge {
        @JavascriptInterface
        fun onState(themeColor: String, isModalOpen: Boolean) {
            modalOpen = isModalOpen
            runOnUiThread { if (!isDestroyed) applyThemeColor(themeColor) }
        }

        // ── Bank SMS: the "This phone" panel on the Bank SMS page ──

        @JavascriptInterface
        fun smsState(): String = SmsLink.state(applicationContext)

        /** Stores the page's new token (blank keeps the current one) and asks for SMS access. */
        @JavascriptInterface
        fun connectSms(token: String) {
            if (token.isNotBlank()) SmsLink.setToken(applicationContext, token)
            runOnUiThread { if (!isDestroyed) askSmsPermission() }
        }

        /** The senders the phone may read: a JSON array of the user's banks' SMS names. */
        @JavascriptInterface
        fun setSmsSenders(json: String) = SmsLink.setSenders(applicationContext, json)

        @JavascriptInterface
        fun disconnectSms() {
            SmsLink.setToken(applicationContext, null)
        }

        /** Sends the inbox's CIB SMS from after [since]; answers through onPhoneSmsCatchUp. */
        @JavascriptInterface
        fun catchUp(since: String) {
            val app = applicationContext
            Thread {
                val result = runCatching { SmsLink.catchUp(app, since) }
                    .getOrElse { JSONObject().put("error", it.message ?: "Could not read messages").toString() }
                runOnUiThread {
                    if (!isDestroyed) web.evaluateJavascript(
                        "window.onPhoneSmsCatchUp && window.onPhoneSmsCatchUp(${JSONObject.quote(result)})", null
                    )
                }
            }.start()
        }
    }

    private companion object {
        const val SMS_PERMISSION_REQUEST = 7

        /** Reports theme-color (changed live on the Account page) and modal state to [PageBridge]. */
        const val PAGE_HOOK_JS = """
            (function () {
              if (window.__alphaAssetsHooked || !window.AlphaAssetsApp) return;
              window.__alphaAssetsHooked = true;
              var queued = false;
              function report() {
                queued = false;
                var meta = document.querySelector('meta[name="theme-color"]');
                AlphaAssetsApp.onState(meta ? meta.content : "", !!document.querySelector(".modal-overlay.open"));
              }
              new MutationObserver(function () {
                if (!queued) { queued = true; requestAnimationFrame(report); }
              }).observe(document.documentElement, { subtree: true, attributes: true, attributeFilter: ["class", "content"] });
              report();
            })();
        """

        const val CLOSE_MODALS_JS =
            """document.querySelectorAll(".modal-overlay.open").forEach(function (m) { m.classList.remove("open"); });"""
    }
}
