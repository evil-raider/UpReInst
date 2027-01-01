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
import android.view.View
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.widget.ImageViewCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.launch
import ru.evilraider.upreinst.R
import ru.evilraider.upreinst.UpReInstApp
import ru.evilraider.upreinst.data.ListFilter
import ru.evilraider.upreinst.databinding.ActivityMainBinding
import ru.evilraider.upreinst.util.OperationStatusManager
import ru.evilraider.upreinst.util.OperationUiState

class MainActivity : AppCompatActivity() {

    private lateinit var b: ActivityMainBinding
    private val appsFragment = AppsFragment()
    private val settingsFragment = SettingsFragment()
    private val handler = Handler(Looper.getMainLooper())
    private var advanceRunnable: Runnable? = null
    private var currentTab: String = TAG_APPS
    private var isLogExpanded: Boolean = false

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
            isLogExpanded = savedInstanceState.getBoolean(KEY_LOG_EXPANDED, false)
        }

        b.tabApps.setOnClickListener {
            if (currentTab == TAG_SETTINGS) {
                val settingsFrag = supportFragmentManager.findFragmentByTag(TAG_SETTINGS) as? SettingsFragment
                if (settingsFrag != null) {
                    settingsFrag.confirmUnsavedSettingsIfNeeded { showTab(TAG_APPS) }
                } else {
                    showTab(TAG_APPS)
                }
            } else {
                showTab(TAG_APPS)
            }
        }
        b.tabSettings.setOnClickListener { showTab(TAG_SETTINGS) }
        updateTabVisuals()

        b.statusHeaderRow.setOnClickListener {
            isLogExpanded = !isLogExpanded
            updateLogDrawerVisibility()
        }
        updateLogDrawerVisibility()

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                OperationStatusManager.state.collect { state ->
                    renderStatusPanel(state)
                }
            }
        }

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

    private fun updateLogDrawerVisibility() {
        b.statusLogContainer.visibility = if (isLogExpanded) View.VISIBLE else View.GONE
        b.statusChevron.text = if (isLogExpanded) "▾" else "▴"
    }

    private fun renderStatusPanel(state: OperationUiState) {
        b.statusHeadline.text = state.headline
        if (state.isRunning) {
            b.statusSpinner.visibility = View.VISIBLE
            b.statusDot.visibility = View.GONE
            if (state.total > 0) {
                b.statusLinearProgress.visibility = View.VISIBLE
                b.statusLinearProgress.isIndeterminate = false
                b.statusLinearProgress.max = state.total
                b.statusLinearProgress.setProgressCompat(state.done.coerceIn(0, state.total), true)
            } else {
                b.statusLinearProgress.visibility = View.VISIBLE
                b.statusLinearProgress.isIndeterminate = true
            }
            b.statusHeadline.setTextColor(ContextCompat.getColor(this, R.color.status_update_text))
        } else {
            b.statusSpinner.visibility = View.GONE
            b.statusLinearProgress.visibility = View.GONE
            b.statusDot.visibility = View.VISIBLE
            val colorRes = if (state.hasError) R.color.status_err_text else R.color.status_ok_text
            val resolved = ContextCompat.getColor(this, colorRes)
            b.statusDot.text = if (state.hasError) "!" else "✓"
            b.statusDot.setTextColor(resolved)
            b.statusHeadline.setTextColor(if (state.hasError) resolved else ContextCompat.getColor(this, R.color.pill_neutral_text))
        }
        val tail = state.lines.takeLast(OperationStatusManager.MAX_LINES)
        b.statusLogText.text = if (tail.isEmpty()) "Журнал событий пока пуст" else tail.joinToString("\n")
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString(KEY_TAB, currentTab)
        outState.putBoolean(KEY_LOG_EXPANDED, isLogExpanded)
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
        (show as? SettingsFragment)?.onTabShown()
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
        private const val KEY_LOG_EXPANDED = "log_expanded"
    }
}
