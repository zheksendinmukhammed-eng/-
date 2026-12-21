package com.sega.emulator

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.JavascriptInterface
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import org.json.JSONObject
import java.io.File

class MainActivity : Activity() {

    private lateinit var webView: WebView

    private inner class JsBridge {
        @JavascriptInterface
        fun openGamePicker() {
            runOnUiThread { pickRomFile() }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        webView = WebView(this)
        webView.layoutParams = ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        )
        setContentView(webView)

        val settings = webView.settings
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.databaseEnabled = true
        settings.mediaPlaybackRequiresUserGesture = false
        settings.allowFileAccess = false
        settings.allowContentAccess = false

        webView.addJavascriptInterface(JsBridge(), "Android")
        webView.webChromeClient = object : WebChromeClient() {
            override fun onShowFileChooser(
                view: WebView?,
                callback: ValueCallback<Array<Uri>>?,
                params: WebChromeClient.FileChooserParams?
            ): Boolean {
                fileChooserCallback?.onReceiveValue(null)
                fileChooserCallback = callback
                val intent = params?.createIntent()
                    ?: Intent(Intent.ACTION_GET_CONTENT).apply { type = "*/*" }
                try {
                    startActivityForResult(intent, REQUEST_WEB_FILE_CHOOSER)
                } catch (e: Exception) {
                    fileChooserCallback?.onReceiveValue(null)
                    fileChooserCallback = null
                }
                return true
            }
        }
        webView.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(
                view: WebView?,
                request: WebResourceRequest?
            ): WebResourceResponse? {
                val url = request?.url ?: return null
                if (url.host != LOCAL_HOST) return null
                val path = url.path ?: return null
                return when {
                    path == "/" || path == "/index.html" -> serveAsset("emulator/index.html")
                    path.startsWith("/data/") -> serveAsset("emulator$path")
                    path.startsWith("/rom/") -> serveRom(Uri.decode(path.removePrefix("/rom/")))
                    else -> notFound()
                }
            }
        }
        webView.loadUrl("https://$LOCAL_HOST/index.html")
    }

    private var fileChooserCallback: ValueCallback<Array<Uri>>? = null

    private fun pickRomFile() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
        }
        try {
            startActivityForResult(intent, REQUEST_PICK_ROM)
        } catch (e: Exception) {
            Toast.makeText(this, "Не удалось открыть файловый picker", Toast.LENGTH_LONG).show()
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        when (requestCode) {
            REQUEST_PICK_ROM -> {
                val uri = data?.data
                if (resultCode == RESULT_OK && uri != null) copyRomAndOpen(uri)
            }
            REQUEST_WEB_FILE_CHOOSER -> {
                val results = if (resultCode == RESULT_OK) {
                    WebChromeClient.FileChooserParams.parseResult(resultCode, data)
                } else {
                    null
                }
                fileChooserCallback?.onReceiveValue(results)
                fileChooserCallback = null
            }
        }
    }

    private fun copyRomAndOpen(uri: Uri) {
        Toast.makeText(this, "Копирование игры…", Toast.LENGTH_SHORT).show()
        Thread {
            try {
                val name = sanitizeFileName(queryDisplayName(uri))
                val romDir = File(filesDir, "roms")
                romDir.mkdirs()
                val dest = File(romDir, name)
                val input = contentResolver.openInputStream(uri)
                    ?: error("Не удалось открыть выбранный файл")
                input.use { inn ->
                    dest.outputStream().use { out -> inn.copyTo(out) }
                }
                val romUrl = "https://$LOCAL_HOST/rom/" + Uri.encode(name)
                runOnUiThread {
                    val script = "window.__openRom && window.__openRom(" +
                        JSONObject.quote(romUrl) + ", " + JSONObject.quote(name) + ")"
                    webView.evaluateJavascript(script, null)
                }
            } catch (e: Exception) {
                runOnUiThread {
                    Toast.makeText(
                        this@MainActivity,
                        "Ошибка при открытии файла: ${e.message}",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }.start()
    }

    private fun queryDisplayName(uri: Uri): String {
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (cursor.moveToFirst() && index >= 0) {
                return cursor.getString(index)
            }
        }
        return "game.bin"
    }

    private fun sanitizeFileName(name: String): String {
        val cleaned = name.replace(Regex("[\\\\/:*?\"<>|]"), "_").trim()
        val base = cleaned.ifEmpty { "game.bin" }
        return if (base.contains('.')) base else "$base.bin"
    }

    private fun serveAsset(path: String): WebResourceResponse {
        return try {
            val stream = assets.open(path)
            WebResourceResponse(mimeFor(path), null, 200, "OK", emptyMap(), stream)
        } catch (e: Exception) {
            notFound()
        }
    }

    private fun serveRom(name: String): WebResourceResponse {
        return try {
            val romDir = File(filesDir, "roms").canonicalFile
            val file = File(romDir, name).canonicalFile
            if (file.parentFile != romDir || !file.isFile) {
                return notFound()
            }
            WebResourceResponse(
                "application/octet-stream", null, 200, "OK", emptyMap(), file.inputStream()
            )
        } catch (e: Exception) {
            notFound()
        }
    }

    private fun notFound(): WebResourceResponse {
        return WebResourceResponse(
            "text/plain", null, 404, "Not Found", emptyMap(), ByteArray(0).inputStream()
        )
    }

    private fun mimeFor(path: String): String = when {
        path.endsWith(".html") -> "text/html"
        path.endsWith(".js") -> "application/javascript"
        path.endsWith(".css") -> "text/css"
        path.endsWith(".json") -> "application/json"
        path.endsWith(".wasm") -> "application/wasm"
        else -> "application/octet-stream"
    }

    override fun onDestroy() {
        if (::webView.isInitialized) {
            webView.destroy()
        }
        super.onDestroy()
    }

    private companion object {
        const val LOCAL_HOST = "emulator.local"
        const val REQUEST_PICK_ROM = 1001
        const val REQUEST_WEB_FILE_CHOOSER = 1002
    }
}
