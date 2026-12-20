package ru.evilraider.upreinst.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import ru.evilraider.upreinst.R
import ru.evilraider.upreinst.UpReInstApp
import ru.evilraider.upreinst.backup.GoogleDriveClient
import ru.evilraider.upreinst.data.ListFilter
import ru.evilraider.upreinst.databinding.ActivityMainBinding

class MainActivity : AppCompatActivity() {

    private lateinit var b: ActivityMainBinding
    private val appsFragment = AppsFragment()
    private val settingsFragment = SettingsFragment()
    private val handler = Handler(Looper.getMainLooper())
    private var advanceRunnable: Runnable? = null

    private val notifPermLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { /* optional permission */ }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityMainBinding.inflate(layoutInflater)
        setContentView(b.root)

        if (savedInstanceState == null) {
            supportFragmentManager.beginTransaction()
                .add(R.id.fragmentContainer, settingsFragment, TAG_SETTINGS).hide(settingsFragment)
                .add(R.id.fragmentContainer, appsFragment, TAG_APPS)
                .commit()
        }

        b.bottomNav.setOnItemSelectedListener { item ->
            when (item.itemId) {
                R.id.nav_apps -> {
                    showTab(TAG_APPS)
                    true
                }
                R.id.nav_settings -> {
                    showTab(TAG_SETTINGS)
                    true
                }
                else -> false
            }
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            notifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }

        handleIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        val app = application as UpReInstApp
        val q = app.db.getQueueState()
        // When user returns Back from store/4PDA/TG, advance queue after configured short delay unless paused!
        if (q.active && !q.paused && q.awaitingReturn) {
            advanceRunnable?.let { handler.removeCallbacks(it) }
            val delay = app.settings.autoReturnDelayMs
            advanceRunnable = Runnable {
                val latest = app.db.getQueueState()
                if (latest.active && !latest.paused && latest.awaitingReturn) {
                    app.queueManager.advanceToNext()
                }
            }
            handler.postDelayed(advanceRunnable!!, delay)
        }
        app.queueManager.ensureOverlaySynced()
    }

    override fun onPause() {
        advanceRunnable?.let { handler.removeCallbacks(it) }
        super.onPause()
    }

    fun openSettingsTab() {
        b.bottomNav.selectedItemId = R.id.nav_settings
    }

    private fun showTab(tag: String) {
        val fm = supportFragmentManager
        val show = fm.findFragmentByTag(tag) ?: return
        val hideTag = if (tag == TAG_APPS) TAG_SETTINGS else TAG_APPS
        val hide = fm.findFragmentByTag(hideTag)
        val tx = fm.beginTransaction()
        if (hide != null) tx.hide(hide)
        tx.show(show).commit()
    }

    private fun handleIntent(intent: Intent?) {
        if (intent == null) return
        // Handle Google Drive OAuth 2.0 PKCE redirect
        val data = intent.data
        if (data != null && data.scheme == "ru.evilraider.upreinst" && data.host == "oauth2redirect") {
            val code = data.getQueryParameter("code")
            val error = data.getQueryParameter("error")
            if (!error.isNullOrBlank()) {
                Toast.makeText(this, "OAuth отменён: $error", Toast.LENGTH_LONG).show()
                return
            }
            if (!code.isNullOrBlank()) {
                val app = application as UpReInstApp
                lifecycleScope.launch {
                    val res = withContext(Dispatchers.IO) {
                        GoogleDriveClient(app.settings).exchangeCodeForToken(code)
                    }
                    res.onSuccess {
                        Toast.makeText(this@MainActivity, "Google Диск подключён!", Toast.LENGTH_LONG).show()
                        openSettingsTab()
                    }.onFailure {
                        Toast.makeText(this@MainActivity, "Ошибка Drive OAuth: ${it.message}", Toast.LENGTH_LONG).show()
                    }
                }
            }
            return
        }

        val filterName = intent.getStringExtra(EXTRA_OPEN_FILTER)
        if (!filterName.isNullOrBlank()) {
            val filter = ListFilter.entries.firstOrNull { it.name == filterName } ?: ListFilter.MANUAL
            b.bottomNav.selectedItemId = R.id.nav_apps
            appsFragment.selectFilter(filter)
        }
    }

    companion object {
        const val EXTRA_OPEN_FILTER = "open_filter"
        private const val TAG_APPS = "apps"
        private const val TAG_SETTINGS = "settings"
    }
}
