package ru.evilraider.upreinst.ui

import android.annotation.SuppressLint
import android.os.Bundle
import android.webkit.CookieManager
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import ru.evilraider.upreinst.UpReInstApp
import ru.evilraider.upreinst.databinding.ActivityFourpdaLoginBinding

class FourPdaLoginActivity : AppCompatActivity() {

    private lateinit var b: ActivityFourpdaLoginBinding

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityFourpdaLoginBinding.inflate(layoutInflater)
        setContentView(b.root)

        val cm = CookieManager.getInstance()
        cm.setAcceptCookie(true)
        cm.setAcceptThirdPartyCookies(b.webView, true)

        b.webView.settings.javaScriptEnabled = true
        b.webView.settings.domStorageEnabled = true
        b.webView.webViewClient = WebViewClient()
        b.webView.loadUrl("https://4pda.to/forum/index.php?act=Login")

        b.btnSaveCookies.setOnClickListener {
            cm.flush()
            val cookie = cm.getCookie("https://4pda.to/forum/index.php").orEmpty()
            if (cookie.isBlank()) {
                Toast.makeText(this, "Куки пусты — сначала выполни вход", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            (application as UpReInstApp).settings.fourPdaCookie = cookie
            Toast.makeText(this, "Куки 4PDA сохранены", Toast.LENGTH_SHORT).show()
            finish()
        }
    }
}
