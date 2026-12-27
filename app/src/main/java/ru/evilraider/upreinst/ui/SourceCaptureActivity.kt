package ru.evilraider.upreinst.ui

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.os.Bundle
import android.view.View
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONTokener
import ru.evilraider.upreinst.UpReInstApp
import ru.evilraider.upreinst.data.AppRecord
import ru.evilraider.upreinst.data.RulePackManager
import ru.evilraider.upreinst.databinding.ActivitySourceCaptureBinding
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * In-app WebView browser that shares cookies with FourPdaLoginActivity and exports
 * the currently open page (rendered DOM HTML + app metadata + pre-extracted link candidates)
 * as a compact ZIP archive ready for external rule authoring.
 */
class SourceCaptureActivity : AppCompatActivity() {

    private lateinit var b: ActivitySourceCaptureBinding
    private var targetRecord: AppRecord? = null

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivitySourceCaptureBinding.inflate(layoutInflater)
        setContentView(b.root)

        val isNight = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = !isNight
            isAppearanceLightNavigationBars = !isNight
        }
        ViewCompat.setOnApplyWindowInsetsListener(b.captureRoot) { view, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }

        val app = application as UpReInstApp
        val recordId = intent.getStringExtra(EXTRA_RECORD_ID).orEmpty()
        targetRecord = recordId.takeIf { it.isNotBlank() }?.let { app.db.getById(it) }
        val rawStartUrl = (intent.getStringExtra(EXTRA_URL)
            ?.takeIf { it.isNotBlank() }
            ?: targetRecord?.effectiveOpenUrl()?.takeIf { it.isNotBlank() }
            ?: "https://4pda.to/forum/").trim()
        val startUrl = when {
            rawStartUrl.isBlank() -> "https://4pda.to/forum/"
            rawStartUrl.startsWith("http://", ignoreCase = true) ||
                rawStartUrl.startsWith("https://", ignoreCase = true) -> rawStartUrl
            rawStartUrl.contains("://") -> "https://4pda.to/forum/"
            else -> "https://$rawStartUrl"
        }

        val cm = CookieManager.getInstance()
        cm.setAcceptCookie(true)
        cm.setAcceptThirdPartyCookies(b.captureWebView, true)

        b.captureWebView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = false
            builtInZoomControls = true
            displayZoomControls = false
            loadWithOverviewMode = true
            useWideViewPort = true
        }
        b.captureWebView.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                if (isFinishing || isDestroyed) return
                b.captureProgress.visibility = if (newProgress in 1..99) View.VISIBLE else View.GONE
                b.captureProgress.progress = newProgress
            }
        }
        b.captureWebView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val url = request?.url?.toString().orEmpty()
                return !(url.startsWith("http://", ignoreCase = true) || url.startsWith("https://", ignoreCase = true))
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                if (isFinishing || isDestroyed) return
                b.captureUrl.text = url.orEmpty()
            }
        }

        b.btnCaptureBack.setOnClickListener {
            if (b.captureWebView.canGoBack()) b.captureWebView.goBack() else finish()
        }
        b.btnCaptureReload.setOnClickListener {
            b.captureWebView.reload()
        }
        b.btnSaveSnapshot.setOnClickListener {
            captureAndShare(app)
        }

        b.captureUrl.text = startUrl
        b.captureWebView.loadUrl(startUrl)
    }

    private fun captureAndShare(app: UpReInstApp) {
        val currentUrl = b.captureWebView.url.orEmpty()
        val pageTitle = b.captureWebView.title.orEmpty()
        val rec = targetRecord ?: AppRecord(
            id = "snapshot:${System.currentTimeMillis()}",
            displayName = pageTitle.ifBlank { "Snapshot" },
            sourceUrl = currentUrl
        )

        b.btnSaveSnapshot.isEnabled = false
        Toast.makeText(this, "Сохраняю DOM и формирую ZIP…", Toast.LENGTH_SHORT).show()

        // Also persist refreshed 4PDA cookie if user browsed while logged in
        if (ru.evilraider.upreinst.net.SourceClients.urlHostMatches(currentUrl, "4pda.to")) {
            runCatching {
                val cm = CookieManager.getInstance()
                cm.flush()
                val cookie = cm.getCookie("https://4pda.to/forum/index.php").orEmpty()
                if (ru.evilraider.upreinst.net.SourceClients.hasValidFourPdaAuthCookie(cookie)) {
                    app.settings.fourPdaCookie = cookie
                }
            }
        }

        b.captureWebView.evaluateJavascript("document.documentElement.outerHTML") { rawJson ->
            if (isFinishing || isDestroyed) return@evaluateJavascript
            val html = runCatching {
                if (rawJson.isNullOrBlank() || rawJson == "null") ""
                else (JSONTokener(rawJson).nextValue() as? String).orEmpty()
            }.getOrDefault("")

            if (html.isBlank()) {
                b.btnSaveSnapshot.isEnabled = true
                Toast.makeText(this, "Страница пустая — дождись загрузки", Toast.LENGTH_SHORT).show()
                return@evaluateJavascript
            }

            lifecycleScope.launch {
                val res = withContext(Dispatchers.IO) {
                    runCatching {
                        val slug = (rec.packageOrModuleId.ifBlank { rec.displayName })
                            .lowercase()
                            .replace(Regex("[^a-z0-9]+"), "_")
                            .trim('_')
                            .take(28)
                            .ifBlank { "page" }
                        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
                        val exportsDir = File(cacheDir, "exports").apply { mkdirs() }
                        val cutoff = System.currentTimeMillis() - 86_400_000L
                        exportsDir.listFiles()?.filter { it.lastModified() < cutoff }?.forEach { runCatching { it.delete() } }
                        val outFile = File(exportsDir, "UpReInst_sample_${slug}_$stamp.zip")
                        RulePackManager.exportSampleArchive(rec, currentUrl, pageTitle, html, outFile)
                    }
                }
                if (isFinishing || isDestroyed) return@launch
                b.btnSaveSnapshot.isEnabled = true
                res.onSuccess { zipFile ->
                    shareZip(zipFile)
                }.onFailure { err ->
                    Toast.makeText(this@SourceCaptureActivity, "Ошибка архива: ${err.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun shareZip(zipFile: File) {
        runCatching {
            val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", zipFile)
            val shareIntent = Intent(Intent.ACTION_SEND).apply {
                type = "application/zip"
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_SUBJECT, zipFile.name)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(shareIntent, "Отправить снимок (${zipFile.length() / 1024} KB)"))
        }.onFailure { err ->
            Toast.makeText(this, "Не удалось поделиться: ${err.message}", Toast.LENGTH_LONG).show()
        }
    }

    override fun onPause() {
        super.onPause()
        b.captureWebView.onPause()
    }

    override fun onResume() {
        super.onResume()
        b.captureWebView.onResume()
    }

    override fun onDestroy() {
        runCatching {
            b.captureWebView.stopLoading()
            b.captureWebView.webChromeClient = null
            b.captureWebView.webViewClient = WebViewClient()
            (b.captureWebView.parent as? android.view.ViewGroup)?.removeView(b.captureWebView)
            b.captureWebView.destroy()
        }
        super.onDestroy()
    }

    companion object {
        private const val EXTRA_RECORD_ID = "record_id"
        private const val EXTRA_URL = "url"

        fun createIntent(context: Context, recordId: String?, url: String): Intent =
            Intent(context, SourceCaptureActivity::class.java).apply {
                if (!recordId.isNullOrBlank()) putExtra(EXTRA_RECORD_ID, recordId)
                putExtra(EXTRA_URL, url)
            }
    }
}
