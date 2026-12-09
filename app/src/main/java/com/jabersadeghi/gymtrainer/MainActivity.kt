package com.jabersadeghi.gymtrainer

import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.app.DownloadManager
import android.content.ContentValues
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.webkit.DownloadListener
import android.webkit.JavascriptInterface
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import java.io.File
import java.io.FileOutputStream

/**
 * مربی باشگاه — یک Activity با WebView که برنامه آفلاین تک‌فایل
 * assets/index.html را لود می‌کند. بدون شبکه، بدون حساب، بدون تبلیغ.
 * داده‌ها در localStorage داخل WebView ذخیره می‌شوند.
 *
 * فقط از APIهای فریم‌ورک اندروید استفاده می‌شود (بدون AndroidX)، تا
 * برنامه بدون Gradle و بدون هیچ وابستگی خارجی هم ساخته شود.
 */
class MainActivity : Activity() {

    private lateinit var webView: WebView
    private var filePathCallback: ValueCallback<Array<Uri>>? = null

    companion object {
        private const val FILE_PICKER_REQUEST = 1001
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        webView = WebView(this)
        setContentView(webView)

        with(webView.settings) {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            allowFileAccess = true
            allowContentAccess = true
            mediaPlaybackRequiresUserGesture = false
            cacheMode = WebSettings.LOAD_DEFAULT
            useWideViewPort = true
            loadWithOverviewMode = true
            builtInZoomControls = false
            displayZoomControls = false
        }

        webView.addJavascriptInterface(AndroidBridge(), "AndroidBridge")

        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(
                view: WebView?,
                request: WebResourceRequest?
            ): Boolean {
                val url = request?.url?.toString().orEmpty()
                // فقط فایل‌های داخلی برنامه؛ هیچ ناوبری خارجی در WebView باز نمی‌شود.
                return !(url.startsWith("file:///android_asset/") || url == "about:blank")
            }
        }

        webView.webChromeClient = object : WebChromeClient() {
            // انتخاب فایل برای ورودی پشتیبان JSON
            override fun onShowFileChooser(
                view: WebView?,
                callback: ValueCallback<Array<Uri>>?,
                params: FileChooserParams?
            ): Boolean {
                filePathCallback?.onReceiveValue(null)
                filePathCallback = callback
                val intent = Intent(Intent.ACTION_GET_CONTENT).apply {
                    type = "application/json"
                    addCategory(Intent.CATEGORY_OPENABLE)
                }
                startActivityForResult(
                    Intent.createChooser(intent, "انتخاب فایل پشتیبان"),
                    FILE_PICKER_REQUEST
                )
                return true
            }

            override fun onJsAlert(
                view: WebView?,
                url: String?,
                message: String?,
                result: android.webkit.JsResult?
            ): Boolean {
                AlertDialog.Builder(this@MainActivity)
                    .setMessage(message)
                    .setPositiveButton("باشه") { _, _ -> result?.confirm() }
                    .setCancelable(false)
                    .show()
                return true
            }

            override fun onJsConfirm(
                view: WebView?,
                url: String?,
                message: String?,
                result: android.webkit.JsResult?
            ): Boolean {
                AlertDialog.Builder(this@MainActivity)
                    .setMessage(message)
                    .setPositiveButton("بله") { _, _ -> result?.confirm() }
                    .setNegativeButton("خیر") { _, _ -> result?.cancel() }
                    .show()
                return true
            }
        }

        webView.setDownloadListener(DownloadListener { url, _, _, _, _ ->
            // دانلودهای http(s) از طریق DownloadManager؛ دانلود خروجی JSON
            // از مسیر AndroidBridge.saveJson انجام می‌شود.
            if (url.startsWith("http://") || url.startsWith("https://")) {
                try {
                    val request = DownloadManager.Request(Uri.parse(url))
                    request.setNotificationVisibility(
                        DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED
                    )
                    val dm = getSystemService(DOWNLOAD_SERVICE) as DownloadManager
                    dm.enqueue(request)
                } catch (e: Exception) {
                    Toast.makeText(this, "دانلود انجام نشد", Toast.LENGTH_SHORT).show()
                }
            }
        })

        if (savedInstanceState == null) {
            webView.loadUrl("file:///android_asset/index.html")
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == FILE_PICKER_REQUEST) {
            val uri = if (resultCode == RESULT_OK) data?.data else null
            filePathCallback?.onReceiveValue(if (uri != null) arrayOf(uri) else null)
            filePathCallback = null
        }
    }

    override fun onBackPressed() {
        if (::webView.isInitialized && webView.canGoBack()) {
            webView.goBack()
        } else {
            super.onBackPressed()
        }
    }

    override fun onDestroy() {
        if (::webView.isInitialized) {
            webView.destroy()
        }
        super.onDestroy()
    }

    /** پل ارتباطی JS برای ذخیره خروجی JSON در پوشه Downloads گوشی. */
    inner class AndroidBridge {
        @JavascriptInterface
        fun saveJson(fileName: String, content: String): String {
            return try {
                val safeName = fileName.replace(Regex("[^A-Za-z0-9._-]"), "_")
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    val values = ContentValues().apply {
                        put(MediaStore.MediaColumns.DISPLAY_NAME, safeName)
                        put(MediaStore.MediaColumns.MIME_TYPE, "application/json")
                        put(
                            MediaStore.MediaColumns.RELATIVE_PATH,
                            Environment.DIRECTORY_DOWNLOADS
                        )
                    }
                    val uri = contentResolver.insert(
                        MediaStore.Downloads.EXTERNAL_CONTENT_URI, values
                    ) ?: return "خطا در ساخت فایل"
                    contentResolver.openOutputStream(uri)?.use { out ->
                        out.write(content.toByteArray(Charsets.UTF_8))
                    }
                } else {
                    val dir = getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
                        ?: return "خطا در دسترسی به حافظه"
                    FileOutputStream(File(dir, safeName)).use { out ->
                        out.write(content.toByteArray(Charsets.UTF_8))
                    }
                }
                runOnUiThread {
                    Toast.makeText(
                        this@MainActivity,
                        "پشتیبان در پوشه Downloads ذخیره شد",
                        Toast.LENGTH_LONG
                    ).show()
                }
                "ok"
            } catch (e: Exception) {
                "خطا: ${e.message}"
            }
        }
    }
}
