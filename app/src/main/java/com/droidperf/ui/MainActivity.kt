package com.droidperf.ui

import android.Manifest
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.graphics.Typeface
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.widget.PopupMenu
import android.widget.Toast
import androidx.core.widget.TextViewCompat
import android.os.Bundle
import android.view.View
import android.widget.ImageView
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.droidperf.R
import com.droidperf.databinding.ActivityMainBinding
import com.droidperf.di.ServiceLocator
import com.droidperf.domain.AccessMode
import com.droidperf.domain.MetricsSnapshot
import com.droidperf.domain.valueOrNull
import com.droidperf.monitoring.network.NetworkMonitor
import com.droidperf.overlay.OverlayService
import com.droidperf.settings.OverlayConfig
import com.droidperf.settings.OverlayPreset
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private val viewModel: MainViewModel by viewModels()

    private enum class Tab { MONITOR, OVERLAY, SETTINGS }
    private var currentTab = Tab.MONITOR
    private var isUpdatingControls = false
    private var graphRangeSeconds = 60
    private var lastSlowRefreshMs = 0L

    // Network card: its own counter reader (TrafficStats, microseconds per call). It lives only
    // while this screen is visible, so it costs nothing in the background.
    private var netMonitor = NetworkMonitor()
    private var lastNetMs = 0L

    private val uiPrefs by lazy { getSharedPreferences("ui_prefs", MODE_PRIVATE) }

    private val notificationPermission = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { /* Overlay continues regardless */ }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!ServiceLocator.settings.isSetupWizardCompleted()) {
            startActivity(Intent(this, SetupWizardActivity::class.java))
            finish()
            return
        }

        try {
            binding = ActivityMainBinding.inflate(layoutInflater)
            setContentView(binding.root)
            binding.root.applySystemBarInsets()

            initGauges()
            setupBottomNav()
            setupMonitorTab()
            setupOverlayTab()
            setupSettingsTab()
            handleTabIntent(intent)
            observeState()
        } catch (t: Throwable) {
            showStartupError(t)
        }
    }

    private var startupFailed = false
    private var renderErrorShown = false

    /** Instead of a black screen: show exactly what failed, in text that can be copied. */
    private fun showStartupError(t: Throwable) {
        startupFailed = true
        val trace = "Android ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT}) " +
            "${Build.MANUFACTURER} ${Build.MODEL}\n\n" + android.util.Log.getStackTraceString(t)
        runCatching { java.io.File(filesDir, "last_crash.txt").writeText(trace.take(16_000)) }
        setContentView(CrashUi.build(this, "Gagal membuka layar utama", trace))
    }

    /** A bad value in one sample must not kill the whole app: log it, tell the user once, go on. */
    private fun onRenderError(t: Throwable) {
        android.util.Log.e("HudDroid", "render failed", t)
        if (renderErrorShown) return
        renderErrorShown = true
        Toast.makeText(this, "Render error: ${t.javaClass.simpleName}: ${t.message}", Toast.LENGTH_LONG).show()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (startupFailed) return
        handleTabIntent(intent)
    }

    private var elevatedAccessSheet: ElevatedAccessBottomSheet? = null

    private fun handleTabIntent(intent: Intent?) {
        val tabName = intent?.getStringExtra("EXTRA_TAB")
        val tab = when (tabName) {
            "OVERLAY" -> Tab.OVERLAY
            "SETTINGS" -> Tab.SETTINGS
            else -> Tab.MONITOR
        }
        switchTab(tab)

        if (intent?.getBooleanExtra("EXTRA_START_OVERLAY", false) == true) {
            if (!viewModel.hasElevatedAccess() && !ServiceLocator.settings.hasSeenPrivilegedPrompt()) {
                showElevatedAccessPrompt()
            } else {
                startOverlayInternal()
            }
        }

        if (intent?.getBooleanExtra("EXTRA_SHOW_ELEVATED_PROMPT", false) == true) {
            val expandGuide = intent.getBooleanExtra("EXTRA_EXPAND_GUIDE", false)
            showElevatedAccessPrompt(expandGuide = expandGuide)
        }
    }

    private fun showElevatedAccessPrompt(expandGuide: Boolean = false, onGranted: (() -> Unit)? = null) {
        if (elevatedAccessSheet == null) {
            elevatedAccessSheet = ElevatedAccessBottomSheet(this) {
                onGranted?.invoke() ?: startOverlayInternal()
            }
        }
        elevatedAccessSheet?.show(expandGuide)
    }

    private fun startOverlayInternal() {
        if (!Permissions.canDrawOverlays(this)) {
            startActivity(Permissions.overlaySettingsIntent(this))
            return
        }
        viewModel.setOverlayEnabled(true)
        val intent = Intent(this, OverlayService::class.java).setAction(OverlayService.ACTION_START)
        if (Permissions.needsNotificationPermission()) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        startForegroundService(intent)
    }

    private fun stopOverlayInternal() {
        viewModel.setOverlayEnabled(false)
        val intent = Intent(this, OverlayService::class.java).setAction(OverlayService.ACTION_STOP)
        startService(intent)
    }

    private fun initGauges() {
        binding.gaugeFps.setGaugeColors(getColor(R.color.accent_green), getColor(R.color.accent_cyan))
        binding.fpsSpark.setSparkline(true)
        binding.fpsSpark.setCapacity(30)
        binding.ringBattery.setColors(getColor(R.color.accent_green), 0xFF12C9A0.toInt(), 0xFF0F3024.toInt())
        binding.ringStorage.setColors(getColor(R.color.accent_green), getColor(R.color.accent_cyan), 0xFF141F4A.toInt())
        graphRangeSeconds = uiPrefs.getInt("graph_range_seconds", 60)
        binding.graphRangeText.text = rangeLabel(graphRangeSeconds)
        applyGraphCapacity()
    }

    private fun rangeLabel(seconds: Int) = when (seconds) {
        300 -> "5 Minutes"
        900 -> "15 Minutes"
        else -> "1 Minute"
    }

    private fun applyGraphCapacity() {
        val cfg = viewModel.config.value
        val intervalMs = if (cfg.enabled) cfg.sampleIntervalMs.coerceIn(250L, 5000L) else 1000L
        binding.fpsHistoryView.setCapacity((graphRangeSeconds * 1000L / intervalMs).toInt())
    }

    private fun showGraphRangeMenu() {
        val menu = PopupMenu(this, binding.graphRangeChip)
        listOf(60, 300, 900).forEachIndexed { i, sec -> menu.menu.add(0, sec, i, rangeLabel(sec)) }
        menu.setOnMenuItemClickListener { item ->
            graphRangeSeconds = item.itemId
            uiPrefs.edit().putInt("graph_range_seconds", graphRangeSeconds).apply()
            binding.graphRangeText.text = rangeLabel(graphRangeSeconds)
            binding.fpsHistoryView.clear()
            applyGraphCapacity()
            true
        }
        menu.show()
    }

    private fun setupBottomNav() {
        binding.navTabMonitor.setOnClickListener { switchTab(Tab.MONITOR) }
        binding.navTabOverlay.setOnClickListener { switchTab(Tab.OVERLAY) }
        binding.navTabSettings.setOnClickListener { switchTab(Tab.SETTINGS) }
    }

    private fun switchTab(tab: Tab) {
        currentTab = tab
        binding.tabMonitorScroll.visibility = if (tab == Tab.MONITOR) View.VISIBLE else View.GONE
        binding.tabOverlayScroll.visibility = if (tab == Tab.OVERLAY) View.VISIBLE else View.GONE
        binding.tabSettingsScroll.visibility = if (tab == Tab.SETTINGS) View.VISIBLE else View.GONE

        val activeColor = getColor(R.color.nav_active)
        val inactiveColor = getColor(R.color.nav_inactive)

        updateNavTab(binding.navIconMonitor, binding.navTextMonitor, binding.navIndicatorMonitor, tab == Tab.MONITOR, activeColor, inactiveColor)
        updateNavTab(binding.navIconOverlay, binding.navTextOverlay, binding.navIndicatorOverlay, tab == Tab.OVERLAY, activeColor, inactiveColor)
        updateNavTab(binding.navIconSettings, binding.navTextSettings, binding.navIndicatorSettings, tab == Tab.SETTINGS, activeColor, inactiveColor)
    }

    private fun updateNavTab(icon: ImageView, label: TextView, indicator: View, active: Boolean, activeColor: Int, inactiveColor: Int) {
        val color = if (active) activeColor else inactiveColor
        icon.setColorFilter(color)
        label.setTextColor(color)
        label.setTypeface(null, if (active) Typeface.BOLD else Typeface.NORMAL)
        indicator.visibility = if (active) View.VISIBLE else View.INVISIBLE
    }

    private fun setupMonitorTab() {
        val brand = SpannableString("HudDroid")
        brand.setSpan(ForegroundColorSpan(Color.WHITE), 0, 3, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        brand.setSpan(ForegroundColorSpan(getColor(R.color.accent_green)), 3, 8, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        brand.setSpan(StyleSpan(Typeface.BOLD_ITALIC), 0, 8, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        binding.headerTitle.text = brand

        binding.textDeviceModel.text = DeviceInfo.deviceName()
        binding.textDeviceSoc.text = DeviceInfo.socName(viewModel.socDescription())
        binding.textDeviceAndroid.text = "Android ${Build.VERSION.RELEASE}"

        binding.quickOverlay.setOnClickListener { switchTab(Tab.OVERLAY) }
        binding.quickAdvanced.setOnClickListener { startActivity(Intent(this, SettingsActivity::class.java)) }
        binding.quickDiagnostics.setOnClickListener { startActivity(Intent(this, DiagnosticsActivity::class.java)) }

        binding.graphRangeChip.setOnClickListener { showGraphRangeMenu() }

        binding.profileMinimal.setOnClickListener { ServiceLocator.settings.setPreset(OverlayPreset.MINIMAL) }
        binding.profileGaming.setOnClickListener { ServiceLocator.settings.setPreset(OverlayPreset.GAMING) }
        binding.profileDetailed.setOnClickListener { ServiceLocator.settings.setPreset(OverlayPreset.DETAILED) }
        binding.profileThermal.setOnClickListener { ServiceLocator.settings.setPreset(OverlayPreset.THERMAL) }
        binding.profileBattery.setOnClickListener { ServiceLocator.settings.setPreset(OverlayPreset.BATTERY) }

        binding.headerRootBadge.setOnClickListener {
            startActivity(Intent(this, AccessActivity::class.java))
        }
    }

    private fun setupOverlayTab() {
        binding.overlayMasterSwitch.setOnCheckedChangeListener { _, isChecked ->
            if (!isUpdatingControls && isChecked != viewModel.config.value.enabled) {
                if (isChecked) {
                    if (!viewModel.hasElevatedAccess() && !ServiceLocator.settings.hasSeenPrivilegedPrompt()) {
                        binding.overlayMasterSwitch.isChecked = false
                        showElevatedAccessPrompt()
                        return@setOnCheckedChangeListener
                    }
                    startOverlayInternal()
                } else {
                    stopOverlayInternal()
                }
            }
        }

        binding.switchFps.setOnCheckedChangeListener { _, v -> if (!isUpdatingControls) viewModel.updateConfig { it.copy(showFps = v) } }
        binding.switchCpu.setOnCheckedChangeListener { _, v -> if (!isUpdatingControls) viewModel.updateConfig { it.copy(showCpu = v) } }
        binding.switchGpu.setOnCheckedChangeListener { _, v -> if (!isUpdatingControls) viewModel.updateConfig { it.copy(showGpu = v) } }
        binding.switchRam.setOnCheckedChangeListener { _, v -> if (!isUpdatingControls) viewModel.updateConfig { it.copy(showRam = v) } }
        binding.switchBatteryTemp.setOnCheckedChangeListener { _, v -> if (!isUpdatingControls) viewModel.updateConfig { it.copy(showBatteryTemp = v, showTemperature = v) } }
        binding.switchCpuTemp.setOnCheckedChangeListener { _, v -> if (!isUpdatingControls) viewModel.updateConfig { it.copy(showCpuTemp = v) } }
        binding.switchFrameTime.setOnCheckedChangeListener { _, v -> if (!isUpdatingControls) viewModel.updateConfig { it.copy(showFrameTime = v) } }

        binding.rowStyleSelect.setOnClickListener {
            startActivity(Intent(this, OverlayStyleActivity::class.java))
        }

        binding.seekOpacity.setLabelFormatter { "${it.toInt()}%" }
        binding.seekOpacity.addOnChangeListener { _, value, fromUser ->
            if (fromUser && !isUpdatingControls) {
                val validProg = value.toInt().coerceIn(10, 100)
                binding.textOpacityVal.text = "$validProg%"
                viewModel.updateConfig { it.copy(textOpacity = validProg / 100f, opacity = validProg / 100f) }
            }
        }

        binding.seekBgOpacity.setLabelFormatter { "${it.toInt()}%" }
        binding.seekBgOpacity.addOnChangeListener { _, value, fromUser ->
            if (fromUser && !isUpdatingControls) {
                val validProg = value.toInt().coerceIn(0, 100)
                binding.textBgOpacityVal.text = "$validProg%"
                viewModel.updateConfig { it.copy(bgOpacity = validProg / 100f) }
            }
        }

        binding.overlayMenuBtn.setOnClickListener {
            startActivity(Intent(this, OverlayStyleActivity::class.java))
        }
    }

    private fun setupSettingsTab() {
        binding.rowPerformanceSettings.setOnClickListener {
            showSamplingIntervalDialog()
        }

        binding.rowAccessPermissions.setOnClickListener {
            startActivity(Intent(this, AccessActivity::class.java))
        }

        binding.rowDiagnostics.setOnClickListener {
            startActivity(Intent(this, DiagnosticsActivity::class.java))
        }
    }

    private fun showSamplingIntervalDialog() {
        val intervals = arrayOf("250 ms (Ultra fast)", "500 ms (Fast)", "1000 ms (Default)", "2000 ms (Battery saver)")
        val msValues = longArrayOf(250L, 500L, 1000L, 2000L)
        val curMs = viewModel.config.value.sampleIntervalMs
        val curIndex = msValues.indexOf(curMs).let { if (it < 0) 2 else it }

        AlertDialog.Builder(this)
            .setTitle("Sampling Interval")
            .setSingleChoiceItems(intervals, curIndex) { dialog, which ->
                viewModel.updateConfig { it.copy(sampleIntervalMs = msValues[which]) }
                dialog.dismiss()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun observeState() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    viewModel.config.collect {
                        runCatching { renderConfig(it) }.onFailure { e ->
                            isUpdatingControls = false
                            onRenderError(e)
                        }
                    }
                }
                launch { viewModel.snapshot.collect { runCatching { renderSnapshot(it) }.onFailure(::onRenderError) } }
            }
        }
    }

    private fun renderConfig(cfg: OverlayConfig) {
        isUpdatingControls = true

        val running = cfg.enabled
        binding.currentProfileLabel.text = cfg.preset.name.lowercase().replace('_', ' ').replaceFirstChar { it.uppercase() }
        updateProfileButton(binding.profileGaming, cfg.preset == OverlayPreset.GAMING, R.color.accent_green)
        updateProfileButton(binding.profileDetailed, cfg.preset == OverlayPreset.DETAILED, R.color.accent_green)
        updateProfileButton(binding.profileMinimal, cfg.preset == OverlayPreset.MINIMAL, R.color.accent_cyan)
        updateProfileButton(binding.profileThermal, cfg.preset == OverlayPreset.THERMAL, R.color.accent_cyan)
        updateProfileButton(binding.profileBattery, cfg.preset == OverlayPreset.BATTERY, R.color.accent_green)
        applyGraphCapacity()

        // Overlay Tab controls
        binding.overlayMasterSwitch.isChecked = running
        binding.switchFps.isChecked = cfg.showFps
        binding.switchCpu.isChecked = cfg.showCpu
        binding.switchGpu.isChecked = cfg.showGpu
        binding.switchRam.isChecked = cfg.showRam
        binding.switchBatteryTemp.isChecked = cfg.showBatteryTemp
        binding.switchCpuTemp.isChecked = cfg.showCpuTemp
        binding.switchFrameTime.isChecked = cfg.showFrameTime

        binding.textStyleVal.text = cfg.osdStyle.name.lowercase().replaceFirstChar { it.uppercase() }
        val textOpacityPct = (cfg.textOpacity * 100).roundToInt().coerceIn(10, 100)
        binding.seekOpacity.value = textOpacityPct.toFloat()
        binding.textOpacityVal.text = "$textOpacityPct%"

        val bgOpacityPct = (cfg.bgOpacity * 100).roundToInt().coerceIn(0, 100)
        binding.seekBgOpacity.value = bgOpacityPct.toFloat()
        binding.textBgOpacityVal.text = "$bgOpacityPct%"

        isUpdatingControls = false
    }

    private fun updateProfileButton(view: TextView, selected: Boolean, idleTint: Int) {
        view.isSelected = selected
        view.setTextColor(getColor(if (selected) R.color.accent_green else R.color.on_surface))
        TextViewCompat.setCompoundDrawableTintList(
            view,
            ColorStateList.valueOf(getColor(if (selected) R.color.accent_green else idleTint)),
        )
    }

    private fun renderSnapshot(snap: MetricsSnapshot) {
        val preferredMode = ServiceLocator.settings.getPreferredAccessMode()
        val isRooted = viewModel.isRootAvailableCached()
        val shizukuOk = ServiceLocator.shizuku.hasPermission()
        val isPreferredActive = when (preferredMode) {
            AccessMode.ROOT -> isRooted
            AccessMode.SHIZUKU -> shizukuOk
        }
        val hasElevated = isPreferredActive || isRooted || shizukuOk
        if (hasElevated) {
            ServiceLocator.settings.setPrivilegedPromptSeen(true)
        }

        val activeModeLabel = when {
            preferredMode == AccessMode.ROOT && isRooted -> "ROOT"
            preferredMode == AccessMode.SHIZUKU && shizukuOk -> "SHIZUKU"
            isRooted -> "ROOT"
            shizukuOk -> "SHIZUKU"
            else -> snap.accessLevel.label.uppercase()
        }

        binding.headerBadgeText.text = activeModeLabel
        val badgeColor = getColor(if (hasElevated) R.color.accent_green else R.color.accent_cyan)
        binding.headerBadgeText.setTextColor(badgeColor)
        binding.headerBadgeIcon.setColorFilter(badgeColor)

        // ---- Hero: FPS gauge + CPU / GPU / RAM / TEMP tiles ----
        val fpsNow = snap.fps.valueOrNull()
        val refresh = snap.displayRefreshRateHz.valueOrNull()?.toDouble() ?: 120.0
        val fpsPercent = if (fpsNow != null && refresh > 0.0) ((fpsNow / refresh) * 100.0).toFloat().coerceIn(0f, 100f) else 0f
        binding.gaugeFps.setGauge("FPS", fpsNow?.let { "%.0f".format(it) } ?: "—", fpsPercent)

        val cpu = snap.cpuTotalPercent.valueOrNull()
        val gpu = snap.gpuUsagePercent.valueOrNull()
        val ramUsed = snap.ramUsedBytes.valueOrNull()
        val ramTotal = snap.ramTotalBytes.valueOrNull()
        val temp = snap.deviceTempC.valueOrNull() ?: snap.batteryTempC.valueOrNull()

        binding.textCpuCompact.text = cpu?.let { "%.0f%%".format(it) } ?: "—"
        binding.textGpuCompact.text = gpu?.let { "%.0f%%".format(it) } ?: "—"
        binding.textRamCompact.text = ramUsed?.let { "%.1f GB".format(it / 1_073_741_824.0) } ?: "—"
        binding.textTempCompact.text = temp?.let { "%.0f°C".format(it) } ?: "—"
        binding.barCpu.progress = cpu?.toInt()?.coerceIn(0, 100) ?: 0
        binding.barGpu.progress = gpu?.toInt()?.coerceIn(0, 100) ?: 0
        binding.barRam.progress = if (ramUsed != null && ramTotal != null && ramTotal > 0L) {
            (ramUsed.toDouble() / ramTotal.toDouble() * 100.0).toInt().coerceIn(0, 100)
        } else 0
        binding.barTemp.progress = temp?.let { ((it / 80.0) * 100.0).toInt().coerceIn(0, 100) } ?: 0

        // ---- Live graph + sparkline ----
        val fpsSample = snap.fps.valueOrNull()?.toFloat()
        binding.fpsHistoryView.addSample(fpsSample)
        binding.fpsSpark.addSample(fpsSample)

        // ---- Device overview ----
        val batteryLevel = snap.batteryLevelPercent.valueOrNull()
        binding.ringBattery.setRing((batteryLevel ?: 0).toFloat(), batteryLevel?.let { "$it%" } ?: "—")
        binding.textTempOverview.text = temp?.let { "%.0f°C".format(it) } ?: "—"
        binding.textPowerUsage.text = powerUsageLabel(snap)

        // ---- Storage (changes slowly: refresh every 10 s) ----
        val nowMs = android.os.SystemClock.elapsedRealtime()
        if (nowMs - lastSlowRefreshMs >= 10_000L) {
            lastSlowRefreshMs = nowMs
            runCatching {
                val stat = StatFs(Environment.getDataDirectory().absolutePath)
                val total = stat.totalBytes
                val used = (total - stat.availableBytes).coerceAtLeast(0L)
                val pct = if (total > 0L) (used.toDouble() / total.toDouble() * 100.0).toFloat() else 0f
                binding.ringStorage.setRing(pct, "${pct.roundToInt()}%")
                binding.textStorageUsed.text = formatStorage(used)
                binding.textStorageTotal.text = "/ ${formatStorage(total)}"
            }.onFailure {
                binding.ringStorage.setRing(0f, "—")
                binding.textStorageUsed.text = "Tidak tersedia"
                binding.textStorageTotal.text = ""
            }
            val net = networkLabel()
            binding.textNetworkOverview.text = net
            binding.textNetType.text = net
        }
        renderNetwork(nowMs)

        // ---- Live telemetry ----
        binding.textFpsCurrent.text = fpsNow?.let { "%.0f".format(it) } ?: "—"
        binding.textFpsAvg.text = snap.fpsAvg.valueOrNull()?.let { "%.1f".format(it) } ?: "—"
        binding.textFpsLow.text = snap.fpsOnePercentLow.valueOrNull()?.let { "%.1f".format(it) } ?: "—"
        binding.textFrameTime.text = snap.frameTimeMs.valueOrNull()?.let { "%.1f ms".format(it) } ?: "—"
        binding.textRefreshRate.text = snap.displayRefreshRateHz.valueOrNull()?.let { "%.0f Hz".format(it) } ?: "—"
        binding.textDeviceTemp.text = snap.deviceTempC.valueOrNull()?.let { "%.1f °C".format(it) }
            ?: snap.batteryTempC.valueOrNull()?.let { "%.1f °C (baterai)".format(it) } ?: "—"
        val charging = snap.batteryCharging.valueOrNull()
        binding.textBatteryState.text = batteryLevel?.let {
            "$it%" + when (charging) { true -> " · Mengisi"; false -> " · Tidak mengisi"; null -> "" }
        } ?: "—"
        val maxClockMhz = snap.cpuFreqMhz.valueOrNull()?.maxOrNull()
        binding.textCpuClock.text = maxClockMhz?.let { "%.2f GHz".format(it / 1000.0) } ?: "—"
        binding.textGpuClock.text = snap.gpuFreqMhz.valueOrNull()?.let { "$it MHz" } ?: "—"
        binding.textPowerDraw.text = powerDrawLabel(snap)
        binding.textRamDetail.text = if (ramUsed != null && ramTotal != null && ramTotal > 0L) {
            "%.1f / %.1f GB".format(ramUsed / 1_073_741_824.0, ramTotal / 1_073_741_824.0)
        } else "—"
        binding.textFpsSource.text = when {
            snap.fpsPackage == null -> if (hasElevated) "Menunggu data" else "Butuh Root / Shizuku"
            snap.fpsPackage == packageName -> if (snap.fps.valueOrNull() != null) "HudDroid (layar ini)" else "Menunggu frame HudDroid"
            else -> snap.fpsPackage
        }

        // ---- Settings tab: access summary ----
        binding.textAccessSubtitle.text = when {
            preferredMode == AccessMode.ROOT && isRooted -> "Root active"
            preferredMode == AccessMode.SHIZUKU && shizukuOk -> "Shizuku active"
            hasElevated -> "Privileged access granted"
            else -> "Standard mode (FPS and GPU load need Root or Shizuku)"
        }
        binding.textAccessSubtitle.setTextColor(
            getColor(if (hasElevated) R.color.accent_green else R.color.on_surface_muted)
        )
        binding.badgeAccessStatus.text = activeModeLabel
        val accessColor = getColor(if (hasElevated) R.color.accent_green else R.color.accent_cyan)
        binding.badgeAccessStatus.setTextColor(accessColor)
        binding.badgeAccessStatus.setBackgroundResource(
            if (hasElevated) R.drawable.bg_card_selected else R.drawable.bg_badge_root
        )
        binding.iconAccessStatus.setColorFilter(accessColor)
    }

    /** Wi-Fi / mobile / offline using NetworkCapabilities (activeNetworkInfo is deprecated and often null). */
    private fun networkLabel(): String = runCatching {
        val cm = getSystemService(CONNECTIVITY_SERVICE) as ConnectivityManager
        val caps = cm.getNetworkCapabilities(cm.activeNetwork)
        when {
            caps == null -> "Offline"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi‑Fi"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "Seluler"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "Ethernet"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> "VPN"
            else -> "Terhubung"
        }
    }.getOrDefault("—")

    /** Derived from the measured battery power draw; shows "—" when the device exposes no counter. */
    /** Device Overview: real battery power in watts (was a vague Hemat / Normal / Tinggi label). */
    private fun powerUsageLabel(snap: MetricsSnapshot): String {
        val charging = snap.batteryCharging.valueOrNull() == true
        val watts = snap.batteryPowerW.valueOrNull()?.let { kotlin.math.abs(it) }
            ?: return if (charging) "Mengisi" else "—"
        return if (charging) "Mengisi %.0f W".format(watts) else "%.1f W".format(watts)
    }

    private fun powerDrawLabel(snap: MetricsSnapshot): String {
        val watts = snap.batteryPowerW.valueOrNull()?.let { kotlin.math.abs(it) } ?: return "—"
        return when (snap.batteryCharging.valueOrNull()) {
            true -> "+%.1f W (mengisi)"
            false -> "%.1f W (dipakai)"
            null -> "%.1f W"
        }.format(watts)
    }

    /** At most one counter read per second, whatever the overlay's sampling interval is. */
    private fun renderNetwork(nowMs: Long) {
        if (nowMs - lastNetMs < 900L) return
        lastNetMs = nowMs
        val sp = netMonitor.sampleSpeed()
        binding.textNetDown.text = sp.downBps?.let { formatSpeed(it) } ?: "—"
        binding.textNetUp.text = sp.upBps?.let { formatSpeed(it) } ?: "—"
        binding.netSpark.addSample(sp.downBps, sp.upBps)
    }

    private fun formatSpeed(bps: Long): String = when {
        bps < 1_024L -> "$bps B/s"
        bps < 1_048_576L -> "%.0f KB/s".format(bps / 1_024.0)
        else -> "%.2f MB/s".format(bps / 1_048_576.0)
    }

    private fun formatStorage(bytes: Long): String {
        val gib = bytes / 1_073_741_824.0
        return if (gib >= 1.0) "%.0f GB".format(gib) else "%.0f MB".format(bytes / 1_048_576.0)
    }

    override fun onResume() {
        super.onResume()
        runCatching { ServiceLocator.shizuku.bindIfPermitted() }
        viewModel.refreshCapabilities()
        netMonitor = NetworkMonitor() // fresh baseline: no huge delta after the screen was away
        lastNetMs = 0L
        viewModel.startUiSampling()
        elevatedAccessSheet?.refreshState()
    }

    override fun onPause() {
        super.onPause()
        viewModel.stopUiSampling()
    }

    override fun onDestroy() {
        elevatedAccessSheet?.dismiss()
        elevatedAccessSheet = null
        super.onDestroy()
    }
}
