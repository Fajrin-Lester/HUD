package com.droidperf.monitoring.storage

import android.os.Environment
import android.os.StatFs
import android.os.SystemClock
import com.droidperf.system.SysFs

/**
 * Internal storage usage (StatFs, no permission) and read/write throughput derived from
 * /proc/diskstats deltas.
 *
 * Cost control: StatFs changes slowly, so it is refreshed at most every [USAGE_TTL_MS];
 * diskstats is a single small file read per sample, and is only read when the card that shows
 * it is enabled (the caller decides). Only whole disks are summed (sdX, mmcblkN, nvmeNnM), never
 * partitions or dm/loop/zram devices, so traffic is not counted twice.
 */
class StorageMonitor {

    data class Usage(val usedBytes: Long, val totalBytes: Long)
    data class Throughput(val readBps: Long, val writeBps: Long)

    private var usage: Usage? = null
    private var usageAt = 0L

    private var lastRead = -1L
    private var lastWrite = -1L
    private var lastAt = 0L

    fun sampleUsage(): Usage? {
        val now = SystemClock.elapsedRealtime()
        usage?.let { if (now - usageAt < USAGE_TTL_MS) return it }
        return try {
            val fs = StatFs(Environment.getDataDirectory().path)
            val total = fs.blockCountLong * fs.blockSizeLong
            val free = fs.availableBlocksLong * fs.blockSizeLong
            if (total <= 0L) null else Usage((total - free).coerceAtLeast(0L), total)
        } catch (_: Throwable) {
            null
        }.also {
            usage = it
            usageAt = now
        }
    }

    /** Null on the first call (warm-up) or when diskstats is unreadable. */
    fun sampleThroughput(): Throughput? {
        val text = SysFs.readText("/proc/diskstats") ?: return null
        var readSectors = 0L
        var writeSectors = 0L
        var found = false
        for (line in text.lineSequence()) {
            val t = line.trim().split(WS)
            if (t.size < 10) continue
            if (!isWholeDisk(t[2])) continue
            val r = t[5].toLongOrNull() ?: continue
            val w = t[9].toLongOrNull() ?: continue
            readSectors += r
            writeSectors += w
            found = true
        }
        if (!found) return null
        val now = SystemClock.elapsedRealtime()
        val rb = readSectors * SECTOR
        val wb = writeSectors * SECTOR
        if (lastRead < 0L || now <= lastAt) {
            lastRead = rb; lastWrite = wb; lastAt = now
            return null
        }
        val dt = (now - lastAt) / 1000.0
        val res = Throughput(
            readBps = ((rb - lastRead).coerceAtLeast(0L) / dt).toLong(),
            writeBps = ((wb - lastWrite).coerceAtLeast(0L) / dt).toLong(),
        )
        lastRead = rb; lastWrite = wb; lastAt = now
        return res
    }

    companion object {
        private const val USAGE_TTL_MS = 15_000L
        private const val SECTOR = 512L
        private val WS = Regex("\\s+")
        private val WHOLE_DISK = Regex("^(sd[a-z]+|mmcblk\\d+|nvme\\d+n\\d+)$")

        fun isWholeDisk(name: String): Boolean = WHOLE_DISK.matches(name)
    }
}
