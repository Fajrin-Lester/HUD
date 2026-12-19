package com.droidperf.overlay

import com.droidperf.domain.Metric
import com.droidperf.domain.MetricsSnapshot
import com.droidperf.settings.OsdStyle
import com.droidperf.settings.OverlayConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RtssFormatterTest {

    private val fullSnapshot = MetricsSnapshot(
        fps = Metric.Available(90.0),
        frameTimeMs = Metric.Available(11.1),
        fpsAvg = Metric.Available(88.4),
        fpsOnePercentLow = Metric.Available(71.2),
        displayRefreshRateHz = Metric.Available(120f),
        cpuTotalPercent = Metric.Available(33.0),
        cpuFreqMhz = Metric.Available(listOf(1800, 2800, 3200)),
        cpuTempC = Metric.Available(37.0),
        gpuUsagePercent = Metric.Available(93.0),
        gpuFreqMhz = Metric.Available(3015),
        gpuTempC = Metric.Available(71.0),
        gpuMemUsedMb = Metric.Available(3572),
        ramUsedBytes = Metric.Available(13_963L * 1_048_576L),
    )

    @Test
    fun `rows follow the reference layout with grouped multi-column metrics`() {
        val lines = MetricsFormatter.rtss(fullSnapshot, OverlayConfig())
        assertEquals(7, lines.size)

        // Row 1: GPU  71 °C  93 %  3015 MHz
        val gpu = lines[0]
        assertEquals("GPU", gpu.label)
        assertEquals(3, gpu.stats.size)
        assertEquals("71", gpu.stats[0].value)
        assertEquals("°C", gpu.stats[0].unit)
        assertEquals("93", gpu.stats[1].value)
        assertEquals("%", gpu.stats[1].unit)
        assertEquals("3015", gpu.stats[2].value)
        assertEquals("MHz", gpu.stats[2].unit)

        // Row 2: MEM  3572 MB
        val mem = lines[1]
        assertEquals("MEM", mem.label)
        assertEquals(1, mem.stats.size)
        assertEquals("3572", mem.stats[0].value)
        assertEquals("MB", mem.stats[0].unit)

        // Row 3: CPU  37 °C  33 %  3200 MHz
        val cpu = lines[2]
        assertEquals("CPU", cpu.label)
        assertEquals(3, cpu.stats.size)
        assertEquals("37", cpu.stats[0].value)
        assertEquals("°C", cpu.stats[0].unit)
        assertEquals("33", cpu.stats[1].value)
        assertEquals("%", cpu.stats[1].unit)
        assertEquals("3200", cpu.stats[2].value)
        assertEquals("MHz", cpu.stats[2].unit)

        // Row 4: RAM  13963 MB
        val ram = lines[3]
        assertEquals("RAM", ram.label)
        assertEquals(1, ram.stats.size)
        assertEquals("13963", ram.stats[0].value)
        assertEquals("MB", ram.stats[0].unit)

        // Row 5: FPS  90 FPS  11.1 ms  120 Hz
        val fpsRow = lines[4]
        assertEquals("FPS", fpsRow.label)
        assertEquals(3, fpsRow.stats.size)
        assertEquals("90", fpsRow.stats[0].value)
        assertEquals("FPS", fpsRow.stats[0].unit)
        assertEquals("11.1", fpsRow.stats[1].value)
        assertEquals("ms", fpsRow.stats[1].unit)
        assertEquals("120", fpsRow.stats[2].value)
        assertEquals("Hz", fpsRow.stats[2].unit)

        // Row 6: AVG  88 FPS    Row 7: 1%LOW  71 FPS
        val avg = lines[5]
        assertEquals("AVG", avg.label)
        assertEquals("88", avg.stats[0].value)
        val low = lines[6]
        assertEquals("1%LOW", low.label)
        assertEquals("71", low.stats[0].value)
        assertEquals("FPS", low.stats[0].unit)
    }

    @Test
    fun `category and value colors match RTSS signature specification`() {
        val lines = MetricsFormatter.rtss(fullSnapshot, OverlayConfig())
        val gpu = lines.first { it.label == "GPU" }
        val mem = lines.first { it.label == "MEM" }
        val cpu = lines.first { it.label == "CPU" }
        val ram = lines.first { it.label == "RAM" }
        val fpsRow = lines.first { it.label == "FPS" }

        // Labels
        assertEquals(MetricsFormatter.COLOR_RTSS_GPU, gpu.labelColor)
        assertEquals(MetricsFormatter.COLOR_RTSS_GPU, mem.labelColor)
        assertEquals(MetricsFormatter.COLOR_RTSS_CPU, cpu.labelColor)
        assertEquals(MetricsFormatter.COLOR_RTSS_CPU, ram.labelColor)
        assertEquals(MetricsFormatter.COLOR_RTSS_API, fpsRow.labelColor)

        // Hardware stat values are RTSS orange
        gpu.stats.forEach { assertEquals(MetricsFormatter.COLOR_RTSS_STAT, it.color) }
        mem.stats.forEach { assertEquals(MetricsFormatter.COLOR_RTSS_STAT, it.color) }
        cpu.stats.forEach { assertEquals(MetricsFormatter.COLOR_RTSS_STAT, it.color) }
        ram.stats.forEach { assertEquals(MetricsFormatter.COLOR_RTSS_STAT, it.color) }

        // Framerate / Frametime stat values are crisp white; the refresh-rate hint is muted gray
        fpsRow.stats.filter { it.unit != "Hz" }
            .forEach { assertEquals(MetricsFormatter.COLOR_RTSS_WHITE, it.color) }
        assertEquals(
            MetricsFormatter.COLOR_RTSS_NA,
            fpsRow.stats.first { it.unit == "Hz" }.color,
        )
    }

    @Test
    fun `unavailable metrics render as gray N A`() {
        val snap = MetricsSnapshot() // all unavailable
        val lines = MetricsFormatter.rtss(snap, OverlayConfig())
        val fpsRow = lines.first { it.label == "FPS" }
        assertEquals("N/A", fpsRow.stats[0].value)
        assertEquals(MetricsFormatter.COLOR_RTSS_NA, fpsRow.stats[0].color)
    }

    @Test
    fun `gpu memory row only appears when the device exposes a counter`() {
        val noMem = fullSnapshot.copy(gpuMemUsedMb = Metric.Unavailable("no GPU memory counter on this device"))
        val lines = MetricsFormatter.rtss(noMem, OverlayConfig())
        assertFalse(lines.any { it.label == "MEM" })
    }

    @Test
    fun `metric group toggles are honored`() {
        val cfg = OverlayConfig(
            showFps = false,
            showCpu = false,
            showGpu = false,
            showTemperature = false,
            showCpuTemp = false,
            showBatteryTemp = false,
            showRam = false,
        )
        val lines = MetricsFormatter.rtss(fullSnapshot, cfg)
        assertTrue(lines.isEmpty())
    }

    @Test
    fun `classic style is unaffected by rtss renderer`() {
        val cfg = OverlayConfig(osdStyle = OsdStyle.RTSS, showFps = true)
        // Classic renderer output is unchanged regardless of the selected style.
        val classic = MetricsFormatter.render(fullSnapshot, cfg)
        assertTrue(classic.any { it.startsWith("FPS") })
        assertFalse(classic.any { it.contains("1% Lows") })
    }
    @Test
    fun `ram row adds a usage percentage only when total memory is known`() {
        val used = 13_963L * 1_048_576L
        val withTotal = fullSnapshot.copy(ramTotalBytes = Metric.Available(used * 2))
        val ram = MetricsFormatter.rtss(withTotal, OverlayConfig()).first { it.label == "RAM" }
        assertEquals(2, ram.stats.size)
        assertEquals("50", ram.stats[1].value)
        assertEquals("%", ram.stats[1].unit)

        val noTotal = MetricsFormatter.rtss(fullSnapshot, OverlayConfig()).first { it.label == "RAM" }
        assertEquals(1, noTotal.stats.size)
    }

    @Test
    fun `battery row works with battery toggle alone and shows level and power`() {
        val snap = fullSnapshot.copy(
            batteryLevelPercent = Metric.Available(81),
            batteryPowerW = Metric.Available(4.52),
            batteryCharging = Metric.Available(false),
        )
        val cfg = OverlayConfig(showBatteryTemp = false, showBattery = true)
        val bat = MetricsFormatter.rtss(snap, cfg).first { it.label == "BAT" }
        assertEquals(2, bat.stats.size)
        assertEquals("81", bat.stats[0].value)
        assertEquals(1, bat.stats[0].slot)
        assertEquals("4.52", bat.stats[1].value)
        assertEquals("W", bat.stats[1].unit)
        assertEquals(2, bat.stats[1].slot)
    }

    @Test
    fun `battery row is relabeled while charging and keeps temperature in the first column`() {
        val snap = fullSnapshot.copy(
            batteryTempC = Metric.Available(38.5),
            batteryLevelPercent = Metric.Available(55),
            batteryCharging = Metric.Available(true),
        )
        val cfg = OverlayConfig(showBatteryTemp = true, showBattery = true)
        val row = MetricsFormatter.rtss(snap, cfg).first { it.label == "CHG" }
        assertEquals("38.5", row.stats[0].value)
        assertEquals(0, row.stats[0].slot)
        assertEquals("55", row.stats[1].value)
    }

    @Test
    fun `network rows fit the numeric column and hide when counters are missing`() {
        val snap = fullSnapshot.copy(
            netDownBytesPerSec = Metric.Available(2_621_440L),
            netUpBytesPerSec = Metric.Available(348_160L),
            netPingMs = Metric.Available(23),
        )
        val cfg = OverlayConfig(showNetwork = true, latencyEnabled = true)
        val lines = MetricsFormatter.rtss(snap, cfg)
        val down = lines.first { it.label == "DOWN" }
        assertEquals("2.5", down.stats[0].value)
        assertEquals("MB/s", down.stats[0].unit)
        val up = lines.first { it.label == "UP" }
        assertEquals("340", up.stats[0].value)
        assertEquals("KB/s", up.stats[0].unit)
        val ping = lines.first { it.label == "PING" }
        assertEquals("23", ping.stats[0].value)
        assertEquals("ms", ping.stats[0].unit)

        // Counters unavailable (network sampling off): no rows, and no fabricated zeros.
        val none = MetricsFormatter.rtss(fullSnapshot, cfg)
        assertFalse(none.any { it.label == "DOWN" || it.label == "UP" || it.label == "PING" })
    }

    @Test
    fun `per core rows reuse the cpu columns when frequencies line up with cores`() {
        val snap = fullSnapshot.copy(
            perCorePercent = Metric.Available(listOf(10.0, 20.0, 30.0)),
        )
        val cfg = OverlayConfig(showPerCore = true)
        val cores = MetricsFormatter.rtss(snap, cfg).filter { it.label.matches(Regex("C\\d+")) }
        assertEquals(listOf("C0", "C1", "C2"), cores.map { it.label })
        assertEquals("20", cores[1].stats[0].value)
        assertEquals(1, cores[1].stats[0].slot)
        assertEquals("2800", cores[1].stats[1].value)
        assertEquals(2, cores[1].stats[1].slot)
    }

    @Test
    fun `per core rows drop frequency instead of misattributing it when counts differ`() {
        val snap = fullSnapshot.copy(
            perCorePercent = Metric.Available(listOf(10.0, 20.0, 30.0)),
            cpuFreqMhz = Metric.Available(listOf(1800, 2800)), // one core had no readable cpufreq node
        )
        val cfg = OverlayConfig(showPerCore = true)
        val cores = MetricsFormatter.rtss(snap, cfg).filter { it.label.matches(Regex("C\\d+")) }
        assertEquals(3, cores.size)
        cores.forEach { assertEquals(1, it.stats.size) }
    }

    @Test
    fun `foreground app and resolution appear as header rows`() {
        val snap = fullSnapshot.copy(
            foregroundPackage = Metric.Available("com.example.game"),
            screenWidth = Metric.Available(2400),
            screenHeight = Metric.Available(1080),
        )
        val cfg = OverlayConfig(showApp = true, showDisplay = true)
        val lines = MetricsFormatter.rtss(snap, cfg)
        assertEquals("com.example.game", lines[0].label)
        assertTrue(lines[0].stats.isEmpty())
        assertEquals("2400x1080", lines[1].label)
    }

    @Test
    fun `long package names are shortened to fit the hud width`() {
        val pkg = "com.verylongcompany.studio.ultimategame.android"
        val snap = fullSnapshot.copy(foregroundPackage = Metric.Available(pkg))
        val header = MetricsFormatter.rtss(snap, OverlayConfig(showApp = true))[0].label
        assertEquals(MetricsFormatter.MAX_HEADER_CHARS, header.length)
        assertTrue(header.startsWith(".."))
        assertTrue(pkg.endsWith(header.removePrefix("..")))
    }
}
