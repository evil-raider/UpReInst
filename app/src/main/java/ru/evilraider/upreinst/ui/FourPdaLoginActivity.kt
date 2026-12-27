package ru.evilraider.upreinst.ui

import android.annotation.SuppressLint
import android.content.res.Configuration
import android.os.Bundle
import android.webkit.CookieManager
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import ru.evilraider.upreinst.UpReInstApp
import ru.evilraider.upreinst.databinding.ActivityFourpdaLoginBinding

class FourPdaLoginActivity : AppCompatActivity() {

    private lateinit var b: ActivityFourpdaLoginBinding

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityFourpdaLoginBinding.inflate(layoutInflater)
        setContentView(b.root)

        val isNight = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = !isNight
            isAppearanceLightNavigationBars = !isNight
        }
        ViewCompat.setOnApplyWindowInsetsListener(b.fourPdaRoot) { view, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }

        val cm = CookieManager.getInstance()
        cm.setAcceptCookie(true)
        cm.setAcceptThirdPartyCookies(b.webView, true)

        b.webView.settings.javaScriptEnabled = true
        b.webView.settings.domStorageEnabled = true
        b.webView.settings.allowFileAccess = false
        b.webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(
                view: android.webkit.WebView?,
                request: android.webkit.WebResourceRequest?
            ): Boolean {
                val url = request?.url?.toString().orEmpty()
                return !(url.startsWith("http://", ignoreCase = true) || url.startsWith("https://", ignoreCase = true))
            }
        }
        b.webView.loadUrl("https://4pda.to/forum/index.php?act=Login")

        b.btnSaveCookies.setOnClickListener {
            cm.flush()
            val cookie = cm.getCookie("https://4pda.to/forum/index.php").orEmpty()
            val hasAuth = cookie.contains("member_id=", ignoreCase = true) &&
                cookie.contains("pass_hash=", ignoreCase = true)
            if (cookie.isBlank() || !hasAuth) {
                Toast.makeText(this, "Вход не выполнен (нет member_id/pass_hash) — сначала авторизуйся на 4PDA", Toast.LENGTH_LONG).show()
                return@setOnClickListener
            }
            (application as UpReInstApp).settings.fourPdaCookie = cookie
            Toast.makeText(this, "Куки 4PDA сохранены", Toast.LENGTH_SHORT).show()
            finish()
        }
    }

    override fun onPause() {
        super.onPause()
        b.webView.onPause()
    }

    override fun onResume() {
        super.onResume()
        b.webView.onResume()
    }

    override fun onDestroy() {
        runCatching {
            b.webView.stopLoading()
            b.webView.webViewClient = WebViewClient()
            (b.webView.parent as? android.view.ViewGroup)?.removeView(b.webView)
            b.webView.destroy()
        }
        super.onDestroy()
    }
}
