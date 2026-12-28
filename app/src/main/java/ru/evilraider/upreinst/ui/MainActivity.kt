package ru.evilraider.upreinst.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.widget.ImageViewCompat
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
    private var currentTab: String = TAG_APPS

    private val notifPermLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { /* optional permission */ }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityMainBinding.inflate(layoutInflater)
        setContentView(b.root)

        val isNight = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = !isNight
            isAppearanceLightNavigationBars = !isNight
        }

        // Respect Android 15 edge-to-edge status bar, camera cutout, and navigation bar insets
        ViewCompat.setOnApplyWindowInsetsListener(b.rootContainer) { _, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            b.fragmentContainer.setPadding(bars.left, bars.top, bars.right, 0)
            b.compactBottomBar.setPadding(bars.left, 0, bars.right, bars.bottom)
            insets
        }
        ViewCompat.requestApplyInsets(b.rootContainer)

        if (savedInstanceState == null) {
            supportFragmentManager.beginTransaction()
                .add(R.id.fragmentContainer, settingsFragment, TAG_SETTINGS).hide(settingsFragment)
                .add(R.id.fragmentContainer, appsFragment, TAG_APPS)
                .commit()
            supportFragmentManager.executePendingTransactions()
            currentTab = TAG_APPS
        } else {
            currentTab = savedInstanceState.getString(KEY_TAB, TAG_APPS)
        }

        b.tabApps.setOnClickListener { showTab(TAG_APPS) }
        b.tabSettings.setOnClickListener { showTab(TAG_SETTINGS) }
        updateTabVisuals()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            notifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }

        if (savedInstanceState == null) {
            handleIntent(intent)
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString(KEY_TAB, currentTab)
        super.onSaveInstanceState(outState)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        val app = application as UpReInstApp
        val q = app.db.queueFlow.value
        // When user returns Back from store/4PDA/TG, advance queue after configured short delay unless paused!
        if (q.active && !q.paused && q.awaitingReturn) {
            advanceRunnable?.let { handler.removeCallbacks(it) }
            val delay = app.settings.autoReturnDelayMs
            advanceRunnable = Runnable {
                app.appScope.launch {
                    val latest = app.db.getQueueState()
                    if (latest.active && !latest.paused && latest.awaitingReturn) {
                        app.queueManager.advanceToNext()
                    }
                }
            }
            handler.postDelayed(advanceRunnable!!, delay)
        }
        app.appScope.launch { app.queueManager.ensureOverlaySynced() }
    }

    override fun onPause() {
        advanceRunnable?.let { handler.removeCallbacks(it) }
        super.onPause()
    }

    fun openSettingsTab() {
        showTab(TAG_SETTINGS)
    }

    private fun showTab(tag: String) {
        currentTab = tag
        val fm = supportFragmentManager
        val show = fm.findFragmentByTag(tag) ?: return
        val hideTag = if (tag == TAG_APPS) TAG_SETTINGS else TAG_APPS
        val hide = fm.findFragmentByTag(hideTag)
        val tx = fm.beginTransaction()
        if (hide != null) tx.hide(hide)
        tx.show(show).commitAllowingStateLoss()
        updateTabVisuals()
    }

    private fun updateTabVisuals() {
        val activeColor = ContextCompat.getColor(this, R.color.seed_primary)
        val inactiveColor = ContextCompat.getColor(this, R.color.pill_neutral_text)
        val appsActive = currentTab == TAG_APPS

        val appsColor = if (appsActive) activeColor else inactiveColor
        val settingsColor = if (appsActive) inactiveColor else activeColor

        ImageViewCompat.setImageTintList(b.tabAppsIcon, ColorStateList.valueOf(appsColor))
        b.tabAppsLabel.setTextColor(appsColor)
        b.tabApps.alpha = if (appsActive) 1f else 0.72f

        ImageViewCompat.setImageTintList(b.tabSettingsIcon, ColorStateList.valueOf(settingsColor))
        b.tabSettingsLabel.setTextColor(settingsColor)
        b.tabSettings.alpha = if (appsActive) 0.72f else 1f
    }

    private fun handleIntent(intent: Intent?) {
        if (intent == null) return
        // Handle Google Drive OAuth 2.0 PKCE redirect
        val data = intent.data
        if (data != null && data.scheme == "ru.evilraider.upreinst" && data.path == "/oauth2redirect") {
            intent.data = null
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
                    if (isFinishing || isDestroyed) return@launch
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
            intent.removeExtra(EXTRA_OPEN_FILTER)
            val filter = ListFilter.entries.firstOrNull { it.name == filterName } ?: ListFilter.MANUAL
            showTab(TAG_APPS)
            val attached = supportFragmentManager.findFragmentByTag(TAG_APPS) as? AppsFragment
            attached?.selectFilter(filter)
        }
    }

    companion object {
        const val EXTRA_OPEN_FILTER = "open_filter"
        private const val TAG_APPS = "apps"
        private const val TAG_SETTINGS = "settings"
        private const val KEY_TAB = "current_tab"
    }
}
