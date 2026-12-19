package com.droidperf.overlay

import android.os.Build
import com.droidperf.domain.MetricsSnapshot
import com.droidperf.domain.valueOrNull
import com.droidperf.settings.OverlayConfig
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/** "label ... value" line inside a dashboard card. */
data class DashRow(val label: String, val value: String)

/** CPU / GPU card: two gauges (utilization, temperature), a hero figure and detail rows. */
data class DashGaugeCard(
    val title: String,
    val subtitle: String,
    val utilPct: Int?,
    val tempC: Int?,
    val heroLabel: String,
    val heroValue: String,
    val heroUnit: String,
    val heroSub: String?,
    val rows: List<DashRow>,
)

data class DashNetCard(
    val down: String,
    val up: String,
    /** Raw rates, only used to feed the sparklines. -1 = unavailable. */
    val downBps: Long,
    val upBps: Long,
)

data class DashStorageCard(
    val subtitle: String,
    val usage: String,
    val frac: Float,
    val read: String?,
    val write: String?,
)

data class DashSoundCard(val route: String, val volumePct: Int?)

data class DashBar(val label: String, val value: String, val frac: Float, val tempC: Int)

data class DashThermalCard(val bars: List<DashBar>)

data class DashRamCard(val utilPct: Int?, val used: String, val total: String, val subtitle: String)

/**
 * Everything the DASHBOARD overlay draws, already formatted. Being a data class means "nothing
 * changed since the last sample" is a cheap equality check, which lets the overlay skip the
 * redraw entirely.
 */
data class DashboardModel(
    val cpu: DashGaugeCard?,
    val gpu: DashGaugeCard?,
    val net: DashNetCard?,
    val storage: DashStorageCard?,
    val sound: DashSoundCard?,
    val thermal: DashThermalCard?,
    val ram: DashRamCard?,
) {
    /** Fingerprint of everything that changes the overlay's size (which cards, how many bars). */
    fun layoutSignature(): Int {
        var h = 11
        fun mix(v: Int) { h = h * 31 + v }
        mix(if (cpu != null) 1 else 0)
        mix(if (gpu != null) 1 else 0)
        mix(if (net != null) 1 else 0)
        mix(if (storage != null) 1 else 0)
        mix(if (storage?.read != null) 1 else 0)
        mix(if (sound != null) 1 else 0)
        mix(thermal?.bars?.size ?: -1)
        mix(if (ram != null) 1 else 0)
        mix(cpu?.rows?.size ?: -1)
        mix(gpu?.rows?.size ?: -1)
        return h
    }

    val cardCount: Int
        get() = listOf(cpu, gpu, net, storage, sound, thermal, ram).count { it != null }

    companion object {
        val EMPTY = DashboardModel(null, null, null, null, null, null, null)
    }
}

/** Turns a [MetricsSnapshot] into a [DashboardModel]. Unavailable sensors become "--", never 0. */
class DashboardFormatter {

    private val socName: String by lazy {
        val soc = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) Build.SOC_MODEL else null
        val raw = soc?.takeIf { it.isNotBlank() && !it.equals("unknown", ignoreCase = true) }
            ?: Build.HARDWARE
            ?: "SOC"
        clip(raw.uppercase(Locale.US))
    }

    fun build(s: MetricsSnapshot, cfg: OverlayConfig): DashboardModel {
        val fpsOn = cfg.dashShowFps && !cfg.dashEco

        // --- CPU ---------------------------------------------------------------------
        val cpu = if (cfg.dashCpu) {
            val clockMhz = s.cpuFreqMhz.valueOrNull()?.maxOrNull()
            val rows = ArrayList<DashRow>(2)
            s.perCorePercent.valueOrNull()?.maxOrNull()?.let {
                rows += DashRow("Peak core", "${it.roundToInt().coerceIn(0, 100)} %")
            }
            s.batteryPowerW.valueOrNull()?.let {
                rows += DashRow("Batt power", String.format(Locale.US, "%.1f W", abs(it)))
            }
            DashGaugeCard(
                title = "CPU",
                subtitle = socName,
                utilPct = s.cpuTotalPercent.valueOrNull()?.roundToInt()?.coerceIn(0, 100),
                tempC = s.cpuTempC.valueOrNull()?.roundToInt(),
                heroLabel = "CLOCK",
                heroValue = clockMhz?.let { ghz(it) } ?: "--",
                heroUnit = if (clockMhz != null) "GHz" else "",
                heroSub = null,
                rows = rows,
            )
        } else null

        // --- GPU ---------------------------------------------------------------------
        val gpu = if (cfg.dashGpu) {
            val clockMhz = s.gpuFreqMhz.valueOrNull()
            val rows = ArrayList<DashRow>(3)
            clockMhz?.let { rows += DashRow("Clock", "$it MHz") }
            s.gpuMemUsedMb.valueOrNull()?.let { mb ->
                rows += DashRow("GPU mem", if (mb >= 1024) String.format(Locale.US, "%.1f GB", mb / 1024.0) else "$mb MB")
            }
            if (fpsOn) s.fpsOnePercentLow.valueOrNull()?.let {
                rows += DashRow("1% low", it.roundToInt().toString())
            }
            val fps = if (fpsOn) s.fps.valueOrNull()?.roundToInt() else null
            val ft = if (fpsOn) s.frameTimeMs.valueOrNull() else null
            DashGaugeCard(
                title = "GPU",
                subtitle = clip(s.gpuVendor.displayName.removePrefix("Qualcomm ")),
                utilPct = s.gpuUsagePercent.valueOrNull()?.roundToInt()?.coerceIn(0, 100),
                tempC = s.gpuTempC.valueOrNull()?.roundToInt(),
                heroLabel = if (fpsOn) "FPS" else "CLOCK",
                heroValue = if (fpsOn) (fps?.toString() ?: "--") else (clockMhz?.let { ghz(it) } ?: "--"),
                heroUnit = if (fpsOn) "" else if (clockMhz != null) "GHz" else "",
                heroSub = if (fpsOn) ft?.let { String.format(Locale.US, "%.1f ms", it) } else null,
                rows = rows,
            )
        } else null

        // --- Network -----------------------------------------------------------------
        val net = if (cfg.dashNetwork) {
            val d = s.netDownBytesPerSec.valueOrNull()
            val u = s.netUpBytesPerSec.valueOrNull()
            DashNetCard(
                down = d?.let { speed(it) } ?: "--",
                up = u?.let { speed(it) } ?: "--",
                downBps = d ?: -1L,
                upBps = u ?: -1L,
            )
        } else null

        // --- Storage -----------------------------------------------------------------
        val storage = if (cfg.dashStorage) {
            val used = s.storageUsedBytes.valueOrNull()
            val total = s.storageTotalBytes.valueOrNull()
            val read = s.diskReadBps.valueOrNull()
            val write = s.diskWriteBps.valueOrNull()
            DashStorageCard(
                subtitle = "Internal",
                usage = if (used != null && total != null) "${size(used)} / ${size(total)}" else "--",
                frac = if (used != null && total != null && total > 0) (used.toFloat() / total).coerceIn(0f, 1f) else 0f,
                read = if (!cfg.dashEco && (read != null || write != null)) (read?.let { speed(it) } ?: "--") else null,
                write = if (!cfg.dashEco && (read != null || write != null)) (write?.let { speed(it) } ?: "--") else null,
            )
        } else null

        // --- Sound -------------------------------------------------------------------
        val sound = if (cfg.dashSound) {
            DashSoundCard(
                route = clip(s.audioRoute.valueOrNull() ?: "--", 22),
                volumePct = s.audioVolumePercent.valueOrNull(),
            )
        } else null

        // --- Thermal (the phone has no fans: show the temperature zones instead) -------
        val thermal = if (cfg.dashThermal) {
            val bars = ArrayList<DashBar>(4)
            fun add(label: String, t: Double?) {
                if (t == null) return
                val c = t.roundToInt()
                bars += DashBar(label, "$c\u00B0C", ((t - 20.0) / 70.0).toFloat().coerceIn(0f, 1f), c)
            }
            add("CPU", s.cpuTempC.valueOrNull())
            add("GPU", s.gpuTempC.valueOrNull())
            add("Battery", s.batteryTempC.valueOrNull())
            add("Skin", s.deviceTempC.valueOrNull())
            DashThermalCard(bars)
        } else null

        // --- RAM ---------------------------------------------------------------------
        val ram = if (cfg.dashRam) {
            val used = s.ramUsedBytes.valueOrNull()
            val total = s.ramTotalBytes.valueOrNull()
            DashRamCard(
                utilPct = if (used != null && total != null && total > 0) {
                    (used * 100f / total).roundToInt().coerceIn(0, 100)
                } else null,
                used = used?.let { size(it) } ?: "--",
                total = total?.let { size(it) } ?: "--",
                subtitle = total?.let { "${size(it)} MEMORY" } ?: "MEMORY",
            )
        } else null

        return DashboardModel(cpu, gpu, net, storage, sound, thermal, ram)
    }

    companion object {
        private fun clip(s: String, max: Int = 16): String =
            if (s.length <= max) s else s.substring(0, max - 1) + "\u2026"

        private fun ghz(mhz: Int): String = String.format(Locale.US, "%.2f", mhz / 1000.0)

        fun speed(bps: Long): String {
            val kb = bps / 1024.0
            return when {
                bps < 1024L -> "$bps B/s"
                kb < 1024.0 -> String.format(Locale.US, if (kb < 10.0) "%.2f KB/s" else "%.0f KB/s", kb)
                else -> String.format(Locale.US, "%.2f MB/s", kb / 1024.0)
            }
        }

        fun size(bytes: Long): String {
            val gb = bytes / 1_073_741_824.0
            return when {
                gb >= 1000.0 -> String.format(Locale.US, "%.1f TB", gb / 1024.0)
                gb >= 10.0 -> String.format(Locale.US, "%.0f GB", gb)
                else -> String.format(Locale.US, "%.1f GB", gb)
            }
        }
    }
}
