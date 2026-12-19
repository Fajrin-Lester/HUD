package com.droidperf.system

import java.io.File

/**
 * Reads small sysfs / proc text nodes. Sysfs reads are cheap but not free, so callers
 * cache aggressively. A missing or permission-denied node returns null, never a default
 * that could be mistaken for a real reading.
 *
 * On modern Android (MIUI/HyperOS in particular) SELinux blocks most /sys and /proc
 * nodes to the app process even when the device is rooted. Callers therefore get a
 * second chance through [privilegedRead]/[privilegedList]/[privilegedExists], which
 * MetricsRepository wires to the active root or Shizuku shell; the shell path only ever
 * runs commands from [com.droidperf.system.shell.SafeCommands] on validated paths.
 */
object SysFs {

    /** Content of [path] via the privileged shell, or null when unavailable/denied. */
    @Volatile
    var privilegedRead: ((path: String) -> String?)? = null

    /** Directory entries of [path] via the privileged shell, or null when unavailable. */
    @Volatile
    var privilegedList: ((path: String) -> List<String>?)? = null

    /** Existence probe of [path] via the privileged shell, or null when unavailable. */
    @Volatile
    var privilegedExists: ((path: String) -> Boolean?)? = null

    /** Batched privileged read: returns path -> content for the nodes that could be read. */
    @Volatile
    var privilegedReadMany: ((paths: List<String>) -> Map<String, String>?)? = null

    /**
     * Reads many numeric nodes. Directly readable ones are read in-process; the rest go through
     * ONE privileged shell call per 48 paths instead of one shell call per node.
     */
    fun readManyLong(paths: List<String>): Map<String, Long> {
        val out = HashMap<String, Long>(paths.size)
        val pending = ArrayList<String>()
        for (p in paths) {
            val direct = try {
                val f = File(p)
                if (f.canRead()) f.readText().trim().toLongOrNull() else null
            } catch (_: Throwable) { null }
            if (direct != null) out[p] = direct else pending.add(p)
        }
        val hook = privilegedReadMany
        if (pending.isNotEmpty() && hook != null) {
            for (chunk in pending.chunked(48)) {
                val res = try { hook(chunk) } catch (_: Throwable) { null } ?: continue
                for ((k, v) in res) v.trim().toLongOrNull()?.let { out[k] = it }
            }
        }
        return out
    }

    /** Batched text read (one-time lookups such as thermal zone types). */
    fun readManyText(paths: List<String>): Map<String, String> {
        val out = HashMap<String, String>(paths.size)
        val pending = ArrayList<String>()
        for (p in paths) {
            val direct = try {
                val f = File(p)
                if (f.canRead()) f.readText().trim() else null
            } catch (_: Throwable) { null }
            if (!direct.isNullOrEmpty()) out[p] = direct else pending.add(p)
        }
        val hook = privilegedReadMany
        if (pending.isNotEmpty() && hook != null) {
            for (chunk in pending.chunked(48)) {
                val res = try { hook(chunk) } catch (_: Throwable) { null } ?: continue
                for ((k, v) in res) if (v.isNotBlank()) out[k] = v.trim()
            }
        }
        return out
    }

    fun readText(path: String): String? = try {
        val f = File(path)
        if (f.exists() && f.canRead()) f.readText().trim()
        else privilegedRead?.invoke(path)?.trim()?.takeIf { it.isNotEmpty() }
    } catch (_: Throwable) {
        null
    }

    private val whitespaceRegex = Regex("\\s+")

    fun readLong(path: String): Long? = readText(path)?.toLongOrNull()
    fun readInt(path: String): Int? = readText(path)?.toIntOrNull()

    /** First parseable number in a possibly multi-token file (e.g. freq tables). */
    fun readFirstInt(path: String): Int? =
        readText(path)?.split(whitespaceRegex)?.firstNotNullOfOrNull { it.toIntOrNull() }

    fun exists(path: String): Boolean = try {
        val f = File(path)
        if (f.exists() && f.canRead()) true
        else privilegedExists?.invoke(path) ?: false
    } catch (_: Throwable) {
        false
    }

    fun listDir(path: String): List<String> = try {
        File(path).list()?.toList() ?: privilegedList?.invoke(path) ?: emptyList()
    } catch (_: Throwable) {
        emptyList()
    }
}
