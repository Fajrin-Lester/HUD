package com.droidperf.monitoring

import android.content.Context
import com.droidperf.di.ServiceLocator
import com.droidperf.domain.AccessLevel
import com.droidperf.domain.AccessMode
import com.droidperf.domain.GpuVendor
import com.droidperf.domain.Metric
import com.droidperf.domain.MetricsSnapshot
import com.droidperf.domain.valueOrNull
import com.droidperf.monitoring.app.ForegroundAppDetector
import com.droidperf.monitoring.audio.AudioMonitor
import com.droidperf.monitoring.storage.StorageMonitor
import com.droidperf.monitoring.battery.BatteryMonitor
import com.droidperf.monitoring.cpu.CpuMonitor
import com.droidperf.monitoring.display.DisplayMonitor
import com.droidperf.monitoring.fps.FpsMonitor
import com.droidperf.monitoring.fps.FpsStatsTracker
import com.droidperf.monitoring.gpu.GpuMonitor
import com.droidperf.monitoring.memory.RamMonitor
import com.droidperf.monitoring.network.NetworkMonitor
import com.droidperf.monitoring.thermal.ThermalMonitor
import com.droidperf.system.SysFs
import com.droidperf.system.capability.Capabilities
import com.droidperf.system.capability.CapabilityDetector
import com.droidperf.system.shell.SafeCommands
import com.droidperf.system.shell.RootShell
import com.droidperf.system.shell.Shell
import com.droidperf.system.shell.ShizukuShell
import com.droidperf.system.shell.StandardShell
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Which metric groups a sampling pass must actually collect. The overlay only needs what it
 * draws; skipping the rest (above all GPU sysfs reads and the `dumpsys` FPS probe, which spawn
 * shell processes) is the biggest CPU/battery saving. Groups that are skipped keep their last
 * value in the snapshot instead of flickering to "unavailable".
 */
data class MetricWants(
    val cpu: Boolean = true,
    val governor: Boolean = true,
    val gpu: Boolean = true,
    val ram: Boolean = true,
    val battery: Boolean = true,
    val thermal: Boolean = true,
    val display: Boolean = true,
    val foreground: Boolean = true,
    val fps: Boolean = true,
    val storage: Boolean = true,
    val diskIo: Boolean = true,
    val audio: Boolean = true,
) {
    companion object {
        val ALL = MetricWants()
    }
}

/**
 * The single place that decides which access level is in force, then samples every
 * metric independently. Each metric is wrapped so one failing interface can never take
 * down the rest; a failure becomes an explained Unavailable, never a crash.
 */
class MetricsRepository(private val context: Context) {

    private val standardShell = StandardShell()
    private val shizukuShell = ShizukuShell()
    private val rootShell = RootShell()

    private val cpu = CpuMonitor()
    private val ram = RamMonitor(context)
    private val battery = BatteryMonitor(context)
    private val thermal = ThermalMonitor(context)
    private val gpu = GpuMonitor()
    private val display = DisplayMonitor(context)
    private val network = NetworkMonitor()
    private val storage = StorageMonitor()
    private val audio = AudioMonitor(context)

    private val foreground = ForegroundAppDetector(context) { activeShell() }
    private val fps = FpsMonitor { activeShell() }

    private val fpsStats = FpsStatsTracker()
    private var fpsStatsPkg: String? = null

    init {
        wirePrivilegedSysFs()
    }

    /**
     * Route sysfs/procfs reads that the app process is denied (SELinux blocks KGSL,
     * cpufreq and /proc/stat on many Android 12+ builds, rooted or not) through the
     * highest privileged shell. Every command is validated by SafeCommands, so this
     * widens what we can *read*, never what we may *execute*.
     */
    private fun wirePrivilegedSysFs() {
        SysFs.privilegedRead = { path -> privilegedCat(path) }
        SysFs.privilegedList = { path -> privilegedLs(path) }
        SysFs.privilegedExists = { path -> privilegedExists(path) }
        SysFs.privilegedReadMany = { paths -> privilegedCatMany(paths) }
    }

    private fun getPreferredMode(): AccessMode {
        return runCatching { ServiceLocator.settings.getPreferredAccessMode() }.getOrDefault(
            if (RootShell.hasSuBinary()) AccessMode.ROOT else AccessMode.SHIZUKU
        )
    }

    /** Standard (app-UID) shell gains nothing; privileged shell is chosen according to preferred mode. */
    private fun privilegedSysShell(): Shell? {
        return if (getPreferredMode() == AccessMode.ROOT) {
            when {
                rootShell.isAvailable() -> rootShell
                shizukuShell.isAvailable() -> shizukuShell
                else -> null
            }
        } else {
            when {
                shizukuShell.isAvailable() -> shizukuShell
                rootShell.isAvailable() -> rootShell
                else -> null
            }
        }
    }

    private fun privilegedCat(path: String): String? {
        val shell = privilegedSysShell() ?: return null
        val cmd = SafeCommands.catNode(path) ?: return null
        return shell.exec(cmd)?.takeIf { it.ok }?.stdout?.joinToString("\n")
    }

    private fun privilegedCatMany(paths: List<String>): Map<String, String>? {
        val shell = privilegedSysShell() ?: return null
        val cmd = SafeCommands.grepNodes(paths) ?: return null
        // grep exits non-zero when some nodes are missing; the readable ones are still printed.
        val res = shell.exec(cmd) ?: return null
        val out = HashMap<String, String>()
        for (line in res.stdout) {
            val i = line.indexOf(':')
            if (i <= 0) continue
            val key = line.substring(0, i)
            if (key !in paths) continue
            out.putIfAbsent(key, line.substring(i + 1))
        }
        return out
    }

    private fun privilegedLs(path: String): List<String>? {
        val shell = privilegedSysShell() ?: return null
        val cmd = SafeCommands.lsNode(path) ?: return null
        return shell.exec(cmd)?.takeIf { it.ok }?.stdout?.map { it.trim() }?.filter { it.isNotEmpty() }
    }

    private fun privilegedExists(path: String): Boolean? {
        val shell = privilegedSysShell() ?: return null
        val cmd = SafeCommands.lsNode(path) ?: return null
        return shell.exec(cmd)?.let { it.ok }
    }

    private val capabilityDetector = CapabilityDetector { level ->
        when (level) {
            AccessLevel.ROOT -> rootShell.isAvailable()
            AccessLevel.SHIZUKU -> shizukuShell.isAvailable()
            AccessLevel.STANDARD -> true
        }
    }

    fun shizukuShell(): ShizukuShell = shizukuShell
    fun rootShell(): RootShell = rootShell

    /** Highest capability shell currently available, honoring preferred access mode. */
    private fun activeShell(): Shell {
        return if (getPreferredMode() == AccessMode.ROOT) {
            when {
                rootShell.isAvailable() -> rootShell
                shizukuShell.isAvailable() -> shizukuShell
                else -> standardShell
            }
        } else {
            when {
                shizukuShell.isAvailable() -> shizukuShell
                rootShell.isAvailable() -> rootShell
                else -> standardShell
            }
        }
    }

    private fun activeAccessLevel(): AccessLevel {
        return if (getPreferredMode() == AccessMode.ROOT) {
            when {
                rootShell.isAvailable() -> AccessLevel.ROOT
                shizukuShell.isAvailable() -> AccessLevel.SHIZUKU
                else -> AccessLevel.STANDARD
            }
        } else {
            when {
                shizukuShell.isAvailable() -> AccessLevel.SHIZUKU
                rootShell.isAvailable() -> AccessLevel.ROOT
                else -> AccessLevel.STANDARD
            }
        }
    }

    private val _snapshot = MutableStateFlow(MetricsSnapshot())
    val snapshot: StateFlow<MetricsSnapshot> = _snapshot.asStateFlow()

    private val _capabilities = MutableStateFlow<Capabilities?>(null)
    val capabilities: StateFlow<Capabilities?> = _capabilities.asStateFlow()

    fun refreshCapabilities() {
        _capabilities.value = capabilityDetector.detect(
            accessLevel = activeAccessLevel(),
            hasUsageAccess = foreground.hasUsageAccess(),
        )
    }

    fun hasUsageAccess(): Boolean = foreground.hasUsageAccess()
    fun socDescription(): String = capabilityDetector.socDescription()
    fun gpuVendor(): GpuVendor = gpu.vendor

    /** Release device-global collection state (SurfaceFlinger timestats). */
    fun shutdown() {
        fps.shutdown()
    }

    /**
     * Collect one snapshot across every metric. Called on a schedule by the service.
     * Each metric is sampled in isolation so a single failure stays local.
     */
    private val sampleLock = Mutex()

    /**
     * Callers may be on the main thread (the overlay service runs on Main), while sampling does
     * blocking sysfs/shell/dumpsys work. It therefore always runs on the IO dispatcher, and an
     * overlapping call is dropped instead of queued so slow shells can never pile up.
     */
    suspend fun sample(
        includeNetwork: Boolean,
        measureSelfFps: Boolean = false,
        wants: MetricWants = MetricWants.ALL,
    ) {
        if (!sampleLock.tryLock()) return
        try {
            withContext(Dispatchers.IO) {
                sampleBlocking(includeNetwork, measureSelfFps, wants)
            }
        } finally {
            sampleLock.unlock()
        }
    }

    private suspend fun sampleBlocking(
        includeNetwork: Boolean,
        measureSelfFps: Boolean,
        wants: MetricWants,
    ) {
        val level = activeAccessLevel()
        val prev = _snapshot.value

        val usage = if (wants.cpu) runCatching { cpu.sampleUsage() }.getOrNull() else null
        val freqs = if (wants.cpu) runCatching { cpu.sampleFrequenciesMhz() }.getOrNull() else null
        val governor = if (wants.governor) runCatching { cpu.sampleGovernor() }.getOrNull() else null
        val ramSample = if (wants.ram) runCatching { ram.sample() }.getOrNull() else null
        val bat = if (wants.battery || wants.thermal) runCatching { battery.sample() }.getOrNull() else null
        val temps = if (wants.thermal) runCatching { thermal.sample() }.getOrNull() else null
        val disp = if (wants.display) runCatching { display.sample() }.getOrNull() else null
        val fgPkg = if (wants.foreground) runCatching { foreground.detect() }.getOrNull() else null
        // The foreground detector deliberately ignores HudDroid itself so the overlay reports the
        // game. When the app's own screen is in front (measureSelfFps) there is no other package,
        // so measure HudDroid's own layer instead of leaving the gauge permanently empty.
        val fgPkgName = fgPkg?.valueOrNull()
        val fpsPkg = if (!wants.fps) prev.fpsPackage else fgPkgName ?: if (measureSelfFps) context.packageName else null
        val fpsSample = if (wants.fps) runCatching { fps.sample(fpsPkg) }.getOrNull() else null
        val net = if (includeNetwork) runCatching { network.sampleSpeed() }.getOrNull() else null
        val storageUsage = if (wants.storage) runCatching { storage.sampleUsage() }.getOrNull() else null
        val diskIo = if (wants.diskIo) runCatching { storage.sampleThroughput() }.getOrNull() else null
        val volume = if (wants.audio) runCatching { audio.sampleVolumePercent() }.getOrNull() else null
        val route = if (wants.audio) runCatching { audio.sampleRoute() }.getOrNull() else null

        // Rolling FPS statistics (average / 1% low) for the RTSS-style OSD. History is
        // per foreground app: switching apps starts a new window rather than mixing.
        if (wants.fps && fpsPkg != fpsStatsPkg) {
            fpsStats.clear()
            fpsStatsPkg = fpsPkg
        }
        if (wants.fps) fpsSample?.fps?.valueOrNull()?.let { fpsStats.feed(it) }
        val fpsAvgMetric: Metric<Double> = if (!wants.fps) prev.fpsAvg else fpsStats.average()
            ?.let { Metric.Available(round1(it)) }
            ?: Metric.Unavailable("collecting frame history")
        val fpsLowMetric: Metric<Double> = if (!wants.fps) prev.fpsOnePercentLow else fpsStats.onePercentLow()
            ?.let { Metric.Available(round1(it)) }
            ?: Metric.Unavailable("collecting frame history")

        _snapshot.value = MetricsSnapshot(
            fps = pick(wants.fps, fpsSample?.fps, prev.fps, "FPS unavailable"),
            frameTimeMs = pick(wants.fps, fpsSample?.frameTimeMs, prev.frameTimeMs, "frame time unavailable"),
            fpsAvg = fpsAvgMetric,
            fpsOnePercentLow = fpsLowMetric,
            displayRefreshRateHz = disp?.refreshRateHz ?: prev.displayRefreshRateHz,
            fpsSource = if (wants.fps) fpsSample?.source ?: "none" else prev.fpsSource,
            fpsPackage = fpsPkg,

            cpuTotalPercent = pick(wants.cpu, usage?.total, prev.cpuTotalPercent, "CPU sample failed"),
            perCorePercent = pick(wants.cpu, usage?.perCore, prev.perCorePercent, "CPU per-core sample failed"),
            cpuFreqMhz = pick(wants.cpu, freqs, prev.cpuFreqMhz, "CPU frequency sample failed"),
            cpuGovernor = pick(wants.governor, governor, prev.cpuGovernor, "governor unavailable"),
            cpuTempC = pick(wants.thermal, temps?.cpu, prev.cpuTempC, "CPU temperature unavailable"),

            gpuUsagePercent = if (wants.gpu) safeMetric { gpu.sampleUsage() } else prev.gpuUsagePercent,
            gpuFreqMhz = if (wants.gpu) safeMetric { gpu.sampleFrequencyMhz() } else prev.gpuFreqMhz,
            gpuTempC = if (wants.gpu) safeMetric { gpu.sampleTemperatureC() } else prev.gpuTempC,
            gpuMemUsedMb = if (wants.gpu) safeMetric { gpu.sampleMemoryUsedMb() } else prev.gpuMemUsedMb,
            gpuVendor = gpu.vendor,

            ramUsedBytes = pick(wants.ram, ramSample?.used, prev.ramUsedBytes, "RAM sample failed"),
            ramTotalBytes = pick(wants.ram, ramSample?.total, prev.ramTotalBytes, "RAM sample failed"),
            ramAvailableBytes = pick(wants.ram, ramSample?.available, prev.ramAvailableBytes, "RAM sample failed"),
            ramCachedBytes = pick(wants.ram, ramSample?.cached, prev.ramCachedBytes, "RAM cached unavailable"),

            deviceTempC = pick(wants.thermal, temps?.device, prev.deviceTempC, "device temperature unavailable"),
            batteryTempC = if (!wants.battery && !wants.thermal) prev.batteryTempC else if (bat?.tempC is Metric.Available) bat.tempC else (temps?.battery ?: Metric.Unavailable("battery temperature unavailable")),

            batteryLevelPercent = pick(wants.battery, bat?.levelPercent, prev.batteryLevelPercent, "battery sample failed"),
            batteryCurrentUa = pick(wants.battery, bat?.currentUa, prev.batteryCurrentUa, "battery current unavailable"),
            batteryVoltageMv = pick(wants.battery, bat?.voltageMv, prev.batteryVoltageMv, "battery voltage unavailable"),
            batteryPowerW = pick(wants.battery, bat?.powerW, prev.batteryPowerW, "battery power unavailable"),
            batteryCharging = pick(wants.battery, bat?.charging, prev.batteryCharging, "charging state unavailable"),

            netDownBytesPerSec = net?.downBps?.let { Metric.Available(it) }
                ?: if (includeNetwork) Metric.Unavailable("network counters unavailable") else Metric.Unavailable("network monitoring is off"),
            netUpBytesPerSec = net?.upBps?.let { Metric.Available(it) }
                ?: if (includeNetwork) Metric.Unavailable("network counters unavailable") else Metric.Unavailable("network monitoring is off"),

            storageUsedBytes = pick(wants.storage, storageUsage?.let { Metric.Available(it.usedBytes) }, prev.storageUsedBytes, "storage stats unavailable"),
            storageTotalBytes = pick(wants.storage, storageUsage?.let { Metric.Available(it.totalBytes) }, prev.storageTotalBytes, "storage stats unavailable"),
            diskReadBps = pick(wants.diskIo, diskIo?.let { Metric.Available(it.readBps) }, prev.diskReadBps, "disk throughput unavailable (/proc/diskstats)"),
            diskWriteBps = pick(wants.diskIo, diskIo?.let { Metric.Available(it.writeBps) }, prev.diskWriteBps, "disk throughput unavailable (/proc/diskstats)"),

            audioVolumePercent = pick(wants.audio, volume?.let { Metric.Available(it) }, prev.audioVolumePercent, "volume unavailable"),
            audioRoute = pick(wants.audio, route?.let { Metric.Available(it) }, prev.audioRoute, "audio route unavailable"),

            screenWidth = pick(wants.display, disp?.width, prev.screenWidth, "screen width unavailable"),
            screenHeight = pick(wants.display, disp?.height, prev.screenHeight, "screen height unavailable"),
            densityDpi = pick(wants.display, disp?.densityDpi, prev.densityDpi, "density unavailable"),

            foregroundPackage = pick(wants.foreground, fgPkg, prev.foregroundPackage, "foreground detection failed"),

            accessLevel = level,
            timestampMs = System.currentTimeMillis(),
        )
    }

    /** A freshly sampled metric if the group was wanted, otherwise the previous value untouched. */
    private fun <T> pick(wanted: Boolean, fresh: Metric<T>?, prev: Metric<T>, reason: String): Metric<T> =
        if (!wanted) prev else fresh ?: Metric.Unavailable(reason)

    private fun <T> safeMetric(block: () -> Metric<T>): Metric<T> =
        runCatching(block).getOrElse { Metric.Unavailable("sample failed: ${it.javaClass.simpleName}") }

    private fun round1(v: Double) = kotlin.math.round(v * 10.0) / 10.0
}
