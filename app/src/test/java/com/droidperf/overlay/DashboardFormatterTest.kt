package com.droidperf.overlay

import com.droidperf.domain.Metric
import com.droidperf.domain.MetricsSnapshot
import com.droidperf.monitoring.storage.StorageMonitor
import com.droidperf.settings.OverlayConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DashboardFormatterTest {

    private val formatter = DashboardFormatter()

    private fun snap() = MetricsSnapshot(
        gpuUsagePercent = Metric.Available(7.4),
        gpuTempC = Metric.Available(57.2),
        gpuFreqMhz = Metric.Available(800),
        fps = Metric.Available(119.6),
        frameTimeMs = Metric.Available(8.4),
        ramUsedBytes = Metric.Available(6_700_000_000L),
        ramTotalBytes = Metric.Available(12_000_000_000L),
        netDownBytesPerSec = Metric.Available(30_000L),
        netUpBytesPerSec = Metric.Available(2_500_000L),
        storageUsedBytes = Metric.Available(100L * 1_073_741_824L),
        storageTotalBytes = Metric.Available(256L * 1_073_741_824L),
        diskReadBps = Metric.Available(0L),
        diskWriteBps = Metric.Available(4096L),
        audioVolumePercent = Metric.Available(53),
        audioRoute = Metric.Available("Speaker"),
        cpuTempC = Metric.Available(58.0),
        batteryTempC = Metric.Available(36.0),
    )

    @Test
    fun `speed picks a sensible unit`() {
        assertEquals("512 B/s", DashboardFormatter.speed(512))
        assertEquals("2.00 KB/s", DashboardFormatter.speed(2048))
        assertEquals("29 KB/s", DashboardFormatter.speed(30_000))
        assertEquals("2.38 MB/s", DashboardFormatter.speed(2_500_000))
    }

    @Test
    fun `size switches to TB`() {
        assertEquals("6.2 GB", DashboardFormatter.size(6_700_000_000L))
        assertEquals("100 GB", DashboardFormatter.size(100L * 1_073_741_824L))
        assertEquals("3.6 TB", DashboardFormatter.size((3.6 * 1024 * 1_073_741_824L).toLong()))
    }

    @Test
    fun `only enabled cards are built`() {
        val cfg = OverlayConfig(
            dashCpu = false, dashGpu = true, dashNetwork = false, dashStorage = false,
            dashSound = false, dashThermal = false, dashRam = true,
        )
        val m = formatter.build(snap(), cfg)
        assertNull(m.cpu)
        assertNotNull(m.gpu)
        assertNull(m.net)
        assertNull(m.storage)
        assertNull(m.sound)
        assertNull(m.thermal)
        assertNotNull(m.ram)
        assertEquals(2, m.cardCount)
    }

    @Test
    fun `gpu card shows fps unless eco mode is on`() {
        val cfg = OverlayConfig(dashCpu = false)
        val gpu = formatter.build(snap(), cfg).gpu!!
        assertEquals("FPS", gpu.heroLabel)
        assertEquals("120", gpu.heroValue)
        assertEquals(7, gpu.utilPct)

        val eco = formatter.build(snap(), cfg.copy(dashEco = true)).gpu!!
        assertEquals("CLOCK", eco.heroLabel)
        assertEquals("0.80", eco.heroValue)
    }

    @Test
    fun `unavailable sensors are dashes never zero`() {
        val m = formatter.build(MetricsSnapshot(), OverlayConfig(dashCpu = false))
        val gpu = m.gpu!!
        assertNull(gpu.utilPct)
        assertNull(gpu.tempC)
        assertEquals("--", gpu.heroValue)
        assertEquals("--", m.net!!.down)
        assertEquals("--", m.storage!!.usage)
        assertNull(m.sound!!.volumePct)
        assertTrue(m.thermal!!.bars.isEmpty())
        assertEquals("--", m.ram!!.used)
    }

    @Test
    fun `eco mode drops disk io rows`() {
        val cfg = OverlayConfig(dashCpu = false)
        assertNotNull(formatter.build(snap(), cfg).storage!!.read)
        assertNull(formatter.build(snap(), cfg.copy(dashEco = true)).storage!!.read)
    }

    @Test
    fun `thermal card lists only available zones`() {
        val m = formatter.build(snap(), OverlayConfig(dashCpu = false))
        assertEquals(listOf("CPU", "GPU", "Battery"), m.thermal!!.bars.map { it.label })
    }

    @Test
    fun `layout signature ignores values but not card set`() {
        val cfg = OverlayConfig(dashCpu = false)
        val a = formatter.build(snap(), cfg)
        val b = formatter.build(snap().copy(gpuUsagePercent = Metric.Available(50.0)), cfg)
        assertEquals(a.layoutSignature(), b.layoutSignature())
        assertNotEquals(a, b)
        val c = formatter.build(snap(), cfg.copy(dashRam = false))
        assertNotEquals(a.layoutSignature(), c.layoutSignature())
    }

    @Test
    fun `identical samples compare equal so the overlay can skip the redraw`() {
        val cfg = OverlayConfig(dashCpu = false)
        assertEquals(formatter.build(snap(), cfg), formatter.build(snap(), cfg))
    }

    @Test
    fun `diskstats only counts whole disks`() {
        assertTrue(StorageMonitor.isWholeDisk("sda"))
        assertTrue(StorageMonitor.isWholeDisk("mmcblk0"))
        assertTrue(StorageMonitor.isWholeDisk("nvme0n1"))
        assertFalse(StorageMonitor.isWholeDisk("sda12"))
        assertFalse(StorageMonitor.isWholeDisk("mmcblk0p3"))
        assertFalse(StorageMonitor.isWholeDisk("dm-5"))
        assertFalse(StorageMonitor.isWholeDisk("zram0"))
        assertFalse(StorageMonitor.isWholeDisk("loop1"))
    }
}
