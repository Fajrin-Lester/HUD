package com.droidperf.overlay

import com.droidperf.domain.MetricsSnapshot
import com.droidperf.domain.valueOrNull
import com.droidperf.settings.OverlayConfig
import java.util.Locale
import kotlin.math.max
import kotlin.math.roundToInt

/** One "label ... value" line. [frac] in 0..1 draws a progress bar, negative means no bar. */
data class AppleRow(val label: String, val value: String, val frac: Float = -1f)

/**
 * CPU or GPU block. [showLoad]/[showTemp] say whether the user wants the figure at all;
 * a null value while wanted means "sensor unavailable" and is drawn as "--", never as 0.
 */
data class AppleSection(
    val title: String,
    val accent: Int,
    val showLoad: Boolean,
    val loadPct: Int?,
    val showTemp: Boolean,
    val tempC: Int?,
    val rows: List<AppleRow>,
)

data class AppleFps(val fps: Int?, val low: Int?, val frameMs: String?)

/** Battery block (the Android counterpart of the PC "12V cable" readout). */
data class AppleBat(val value: String, val unit: String, val frac: Float)

data class AppleModel(
    val cpu: AppleSection?,
    val gpu: AppleSection?,
    val fps: AppleFps?,
    val bat: AppleBat?,
) {
    /**
     * Fingerprint of everything that changes the overlay's *size*: which blocks exist and how
     * many characters each text has. Values are drawn with tabular digits, so a new number with
     * the same digit count never needs a new measure pass.
     */
    fun signature(): Int {
        var h = 7
        fun mix(v: Int) { h = h * 31 + v }
        fun digits(n: Int?): Int = when {
            n == null -> 0
            n < 0 -> 4
            n < 10 -> 1
            n < 100 -> 2
            else -> 3
        }
        fun section(s: AppleSection?) {
            if (s == null) { mix(0); return }
            mix(1)
            mix(if (s.showLoad) 1 + digits(s.loadPct) else 0)
            mix(if (s.showTemp) 1 + digits(s.tempC) else 0)
            for (r in s.rows) {
                mix(r.label.length); mix(r.value.length); mix(if (r.frac >= 0f) 1 else 0)
            }
        }
        section(cpu)
        section(gpu)
        if (fps == null) mix(0) else {
            mix(1); mix(digits(fps.fps)); mix(digits(fps.low)); mix(fps.frameMs?.length ?: 0)
        }
        if (bat == null) mix(0) else {
            mix(1); mix(bat.value.length); mix(bat.unit.length)
        }
        return h
    }

    companion object {
        val EMPTY = AppleModel(null, null, null, null)
    }
}

/**
 * Turns a [MetricsSnapshot] into an [AppleModel]. Stateful only for the "peak clock" values that
 * give the Clock bars a sensible 100 % (the real max frequency is not in the snapshot).
 */
class AppleFormatter {

    private var cpuPeakMhz = 0
    private var gpuPeakMhz = 0

    fun build(s: MetricsSnapshot, cfg: OverlayConfig): AppleModel {
        val ramUsed = s.ramUsedBytes.valueOrNull()
        val ramTotal = s.ramTotalBytes.valueOrNull()

        // --- CPU ----------------------------------------------------------------------
        val cpu = if (cfg.showCpu || cfg.showCpuTemp) {
            val rows = ArrayList<AppleRow>(3)
            s.cpuFreqMhz.valueOrNull()?.maxOrNull()?.let { mhz ->
                cpuPeakMhz = max(cpuPeakMhz, mhz)
                rows += AppleRow("Clock", clock(mhz), mhz.toFloat() / cpuPeakMhz.coerceAtLeast(1))
            }
            if (cfg.showRam && ramUsed != null) {
                val frac = if (ramTotal != null && ramTotal > 0) ramUsed.toFloat() / ramTotal else -1f
                rows += AppleRow("RAM", gb(ramUsed), frac)
            }
            if (cfg.showBatteryTemp) {
                s.batteryTempC.valueOrNull()?.let {
                    rows += AppleRow("Bat", "${it.roundToInt()}\u00B0C", (it / 60.0).toFloat().coerceIn(0f, 1f))
                }
            }
            AppleSection(
                title = "CPU",
                accent = COLOR_CPU,
                showLoad = cfg.showCpu,
                loadPct = s.cpuTotalPercent.valueOrNull()?.roundToInt()?.coerceIn(0, 100),
                showTemp = cfg.showCpuTemp,
                tempC = s.cpuTempC.valueOrNull()?.roundToInt(),
                rows = rows,
            )
        } else null

        // --- GPU ----------------------------------------------------------------------
        val gpu = if (cfg.showGpu || cfg.showTemperature) {
            val rows = ArrayList<AppleRow>(2)
            s.gpuFreqMhz.valueOrNull()?.let { mhz ->
                gpuPeakMhz = max(gpuPeakMhz, mhz)
                rows += AppleRow("Clock", clock(mhz), mhz.toFloat() / gpuPeakMhz.coerceAtLeast(1))
            }
            if (cfg.showGpu) {
                s.gpuMemUsedMb.valueOrNull()?.let { mb ->
                    val frac = if (ramTotal != null && ramTotal > 0) {
                        (mb * 1_048_576f / ramTotal).coerceIn(0f, 1f)
                    } else -1f
                    rows += AppleRow("VRAM", if (mb >= 1024) String.format(Locale.US, "%.1f GB", mb / 1024.0) else "$mb MB", frac)
                }
            }
            AppleSection(
                title = "GPU",
                accent = COLOR_GPU,
                showLoad = cfg.showGpu,
                loadPct = s.gpuUsagePercent.valueOrNull()?.roundToInt()?.coerceIn(0, 100),
                showTemp = cfg.showTemperature,
                tempC = s.gpuTempC.valueOrNull()?.roundToInt(),
                rows = rows,
            )
        } else null

        // --- FPS ----------------------------------------------------------------------
        val fps = if (cfg.showFps) {
            AppleFps(
                fps = s.fps.valueOrNull()?.roundToInt(),
                low = s.fpsOnePercentLow.valueOrNull()?.roundToInt(),
                frameMs = if (cfg.showFrameTime) {
                    s.frameTimeMs.valueOrNull()?.let { String.format(Locale.US, "%.1f ms", it) }
                } else null,
            )
        } else null

        // --- Battery ------------------------------------------------------------------
        val bat = if (cfg.appleShowBattery || cfg.showBattery) {
            val level = s.batteryLevelPercent.valueOrNull()
            val mv = s.batteryVoltageMv.valueOrNull()
            val frac = ((level ?: 0) / 100f).coerceIn(0f, 1f)
            when {
                mv != null && mv > 0 -> AppleBat(String.format(Locale.US, "%.2f", mv / 1000.0), "V", frac)
                level != null -> AppleBat(level.toString(), "%", frac)
                else -> null
            }
        } else null

        return AppleModel(cpu, gpu, fps, bat)
    }

    companion object {
        const val COLOR_CPU = 0xFF0A84FF.toInt()
        const val COLOR_GPU = 0xFFBF5AF2.toInt()
        const val COLOR_FPS = 0xFF30D158.toInt()
        const val COLOR_WARM = 0xFFFF9F0A.toInt()
        const val COLOR_HOT = 0xFFFF453A.toInt()

        private fun clock(mhz: Int): String =
            if (mhz >= 1000) String.format(Locale.US, "%.2f GHz", mhz / 1000.0) else "$mhz MHz"

        private fun gb(bytes: Long): String =
            String.format(Locale.US, "%.1f GB", bytes / 1_073_741_824.0)
    }
}
