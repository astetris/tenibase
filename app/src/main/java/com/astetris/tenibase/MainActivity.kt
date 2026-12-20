package com.astetris.tenibase

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.Settings
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.core.content.FileProvider
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.File
import java.io.FileOutputStream
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL

class MainActivity : Activity() {

    private lateinit var webView: WebView
    private val defaultRepo = "astetris/tenibase"

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        window.statusBarColor = Color.parseColor("#0b132b")
        window.navigationBarColor = Color.parseColor("#0b132b")

        webView = WebView(this)
        setContentView(webView)

        val settings = webView.settings
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.mediaPlaybackRequiresUserGesture = false
        settings.cacheMode = WebSettings.LOAD_DEFAULT
        settings.allowFileAccess = true
        settings.mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW

        webView.setBackgroundColor(Color.parseColor("#0b132b"))
        webView.webViewClient = WebViewClient()
        webView.webChromeClient = WebChromeClient()
        webView.addJavascriptInterface(AndroidBridge(this), "AndroidBridge")
        webView.loadUrl("file:///android_asset/index.html")

        hideSystemBars()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideSystemBars()
    }

    private fun hideSystemBars() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.insetsController?.let {
                it.hide(WindowInsets.Type.statusBars() or WindowInsets.Type.navigationBars())
                it.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = (
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                or View.SYSTEM_UI_FLAG_FULLSCREEN
                or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
            )
        }
    }

    private fun getPkgInfo(): PackageInfo {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            packageManager.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(0))
        } else {
            @Suppress("DEPRECATION")
            packageManager.getPackageInfo(packageName, 0)
        }
    }

    @Suppress("DEPRECATION")
    private fun getPkgVersionCode(info: PackageInfo): Long {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) info.longVersionCode else info.versionCode.toLong()
    }

    private fun evalJs(script: String) {
        runOnUiThread {
            webView.evaluateJavascript(script, null)
        }
    }

    private fun httpGetJson(urlStr: String): Pair<Int, String> {
        val conn = URL(urlStr).openConnection() as HttpURLConnection
        conn.requestMethod = "GET"
        conn.connectTimeout = 10000
        conn.readTimeout = 12000
        conn.setRequestProperty("User-Agent", "Tenibase-Android-App")
        conn.setRequestProperty("Accept", "application/vnd.github+json")
        return try {
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = if (stream != null) BufferedReader(InputStreamReader(stream)).use { it.readText() } else ""
            Pair(code, text)
        } finally {
            conn.disconnect()
        }
    }

    private fun openConnectionFollowRedirects(urlStr: String): HttpURLConnection {
        var current = urlStr
        for (i in 0..5) {
            val conn = URL(current).openConnection() as HttpURLConnection
            conn.instanceFollowRedirects = false
            conn.connectTimeout = 15000
            conn.readTimeout = 30000
            conn.setRequestProperty("User-Agent", "Tenibase-Android-App")
            val code = conn.responseCode
            if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                val loc = conn.getHeaderField("Location")
                conn.disconnect()
                if (loc.isNullOrBlank()) throw Exception("Redirect location empty")
                current = loc
            } else {
                return conn
            }
        }
        throw Exception("Too many redirects")
    }

    private fun installApkFile(file: File) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !packageManager.canRequestPackageInstalls()) {
            val res = JSONObject()
            res.put("status", "PERMISSION_NEEDED")
            res.put("message", "設定画面で『この提供元のアプリを許可』をONにしてから、もう一度インストールを押してください。")
            evalJs("window.onUpdateDownloadState && window.onUpdateDownloadState(${JSONObject.quote(res.toString())})")
            try {
                val intent = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName"))
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                startActivity(intent)
            } catch (_: Exception) {}
            return
        }

        val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        startActivity(intent)

        val res = JSONObject()
        res.put("status", "INSTALLING")
        res.put("message", "インストーラーを起動しました")
        evalJs("window.onUpdateDownloadState && window.onUpdateDownloadState(${JSONObject.quote(res.toString())})")
    }

    inner class AndroidBridge(private val context: Context) {

        @JavascriptInterface
        fun vibrate(ms: Long) {
            try {
                val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    val manager = context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager
                    manager.defaultVibrator
                } else {
                    @Suppress("DEPRECATION")
                    context.getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    vibrator.vibrate(VibrationEffect.createOneShot(ms, VibrationEffect.DEFAULT_AMPLITUDE))
                } else {
                    @Suppress("DEPRECATION")
                    vibrator.vibrate(ms)
                }
            } catch (_: Exception) {}
        }

        @JavascriptInterface
        fun getAppInfo(): String {
            val info = getPkgInfo()
            val obj = JSONObject()
            obj.put("versionName", info.versionName ?: "1.1.0")
            obj.put("versionCode", getPkgVersionCode(info))
            obj.put("repo", defaultRepo)
            obj.put("packageName", packageName)
            return obj.toString()
        }

        @JavascriptInterface
        fun openExternalUrl(url: String) {
            runOnUiThread {
                try {
                    val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
                    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    startActivity(intent)
                } catch (_: Exception) {}
            }
        }

        @JavascriptInterface
        fun checkUpdate(repoInput: String) {
            val repo = if (repoInput.isBlank()) defaultRepo else repoInput.trim()
            Thread {
                val out = JSONObject()
                try {
                    val info = getPkgInfo()
                    val currentVer = info.versionName ?: "1.0.0"
                    out.put("currentVersion", currentVer)

                    var (code, body) = httpGetJson("https://api.github.com/repos/$repo/releases/latest")
                    var releaseObj: JSONObject? = null
                    if (code == 200) {
                        releaseObj = JSONObject(body)
                    } else {
                        // /latest が無い場合は全リリース一覧の先頭をフォールバック取得
                        val fb = httpGetJson("https://api.github.com/repos/$repo/releases?per_page=1")
                        code = fb.first
                        if (code == 200) {
                            val arr = JSONArray(fb.second)
                            if (arr.length() > 0) releaseObj = arr.getJSONObject(0)
                        }
                    }

                    if (releaseObj == null) {
                        out.put("ok", false)
                        out.put("error", "リリース情報を取得できませんでした (HTTP $code)")
                    } else {
                        val tag = releaseObj.optString("tag_name", "")
                        val name = releaseObj.optString("name", tag)
                        val notes = releaseObj.optString("body", "")
                        val htmlUrl = releaseObj.optString("html_url", "https://github.com/$repo/releases/latest")
                        val publishedAt = releaseObj.optString("published_at", "")
                        var apkUrl = ""
                        val assets = releaseObj.optJSONArray("assets")
                        if (assets != null) {
                            for (i in 0 until assets.length()) {
                                val a = assets.getJSONObject(i)
                                if (a.optString("name", "").endsWith(".apk")) {
                                    apkUrl = a.optString("browser_download_url", "")
                                    break
                                }
                            }
                        }
                        out.put("ok", true)
                        out.put("tag", tag)
                        out.put("name", name)
                        out.put("notes", notes)
                        out.put("publishedAt", publishedAt)
                        out.put("apkUrl", apkUrl)
                        out.put("htmlUrl", htmlUrl)
                    }
                } catch (e: Exception) {
                    out.put("ok", false)
                    out.put("error", "通信エラー: ${e.message ?: "接続できません"}")
                }
                evalJs("window.onUpdateCheckResult && window.onUpdateCheckResult(${JSONObject.quote(out.toString())})")
            }.start()
        }

        @JavascriptInterface
        fun downloadAndInstallApk(apkUrl: String) {
            Thread {
                try {
                    val startObj = JSONObject().put("status", "DOWNLOADING").put("progress", 0).put("message", "APKをダウンロード中...")
                    evalJs("window.onUpdateDownloadState && window.onUpdateDownloadState(${JSONObject.quote(startObj.toString())})")

                    val conn = openConnectionFollowRedirects(apkUrl)
                    if (conn.responseCode !in 200..299) {
                        throw Exception("HTTP ${conn.responseCode}")
                    }
                    val total = conn.contentLengthLong
                    val outDir = getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: cacheDir
                    val apkFile = File(outDir, "tenibase-update.apk")
                    if (apkFile.exists()) apkFile.delete()

                    conn.inputStream.use { input ->
                        FileOutputStream(apkFile).use { output ->
                            val buf = ByteArray(8192)
                            var downloaded = 0L
                            var lastPct = -1
                            while (true) {
                                val n = input.read(buf)
                                if (n == -1) break
                                output.write(buf, 0, n)
                                downloaded += n
                                if (total > 0) {
                                    val pct = ((downloaded * 100) / total).toInt().coerceIn(0, 100)
                                    if (pct != lastPct && (pct % 5 == 0 || pct == 100)) {
                                        lastPct = pct
                                        val pObj = JSONObject().put("status", "DOWNLOADING").put("progress", pct).put("message", "ダウンロード中... ${pct}%")
                                        evalJs("window.onUpdateDownloadState && window.onUpdateDownloadState(${JSONObject.quote(pObj.toString())})")
                                    }
                                }
                            }
                        }
                    }
                    conn.disconnect()
                    runOnUiThread { installApkFile(apkFile) }
                } catch (e: Exception) {
                    val errObj = JSONObject().put("status", "ERROR").put("message", "DL失敗: ${e.message ?: "不明なエラー"}")
                    evalJs("window.onUpdateDownloadState && window.onUpdateDownloadState(${JSONObject.quote(errObj.toString())})")
                }
            }.start()
        }
    }
}
