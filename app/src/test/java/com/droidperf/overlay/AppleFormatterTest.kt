package com.droidperf.overlay

import com.droidperf.domain.Metric
import com.droidperf.domain.MetricsSnapshot
import com.droidperf.settings.OverlayConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppleFormatterTest {

    private fun snap(
        cpu: Double = 38.4,
        gpu: Double = 96.6,
        fps: Double = 143.7,
        mv: Int = 4120,
    ) = MetricsSnapshot(
        fps = Metric.Available(fps),
        frameTimeMs = Metric.Available(6.94),
        fpsOnePercentLow = Metric.Available(118.2),
        cpuTotalPercent = Metric.Available(cpu),
        cpuFreqMhz = Metric.Available(listOf(1800, 2956, 2400)),
        cpuTempC = Metric.Available(68.2),
        gpuUsagePercent = Metric.Available(gpu),
        gpuFreqMhz = Metric.Available(805),
        gpuTempC = Metric.Available(62.0),
        ramUsedBytes = Metric.Available(5_000_000_000L),
        ramTotalBytes = Metric.Available(10_000_000_000L),
        batteryLevelPercent = Metric.Available(80),
        batteryVoltageMv = Metric.Available(mv),
        batteryTempC = Metric.Available(36.0),
    )

    private val cfg = OverlayConfig()

    @Test
    fun `values are rounded and use the busiest core clock`() {
        val m = AppleFormatter().build(snap(), cfg)
        val cpu = m.cpu!!
        assertEquals(38, cpu.loadPct)
        assertEquals(68, cpu.tempC)
        assertEquals("2.96 GHz", cpu.rows.first { it.label == "Clock" }.value)
        assertEquals(97, m.gpu!!.loadPct)
        assertEquals("805 MHz", m.gpu!!.rows.first { it.label == "Clock" }.value)
        assertEquals(144, m.fps!!.fps)
        assertEquals(118, m.fps!!.low)
        assertEquals("6.9 ms", m.fps!!.frameMs)
    }

    @Test
    fun `battery shows voltage in volts`() {
        val bat = AppleFormatter().build(snap(mv = 4120), cfg).bat!!
        assertEquals("4.12", bat.value)
        assertEquals("V", bat.unit)
        assertEquals(0.8f, bat.frac, 0.001f)
    }

    @Test
    fun `unavailable sensor stays null instead of becoming zero`() {
        val s = snap().copy(cpuTotalPercent = Metric.Unavailable("no access"))
        val cpu = AppleFormatter().build(s, cfg).cpu!!
        assertTrue(cpu.showLoad)
        assertNull(cpu.loadPct)
    }

    @Test
    fun `hidden groups are absent`() {
        val m = AppleFormatter().build(
            snap(),
            cfg.copy(showGpu = false, showTemperature = false, showFps = false, appleShowBattery = false),
        )
        assertNull(m.gpu)
        assertNull(m.fps)
        assertNull(m.bat)
        assertNotNull(m.cpu)
    }

    @Test
    fun `signature only changes when the size can change`() {
        val f = AppleFormatter()
        val a = f.build(snap(cpu = 38.0), cfg).signature()
        val sameDigits = f.build(snap(cpu = 41.0), cfg).signature()
        val moreDigits = f.build(snap(cpu = 100.0), cfg).signature()
        assertEquals(a, sameDigits)
        assertNotEquals(a, moreDigits)
    }
}
