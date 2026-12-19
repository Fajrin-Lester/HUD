package com.droidperf.monitoring.audio

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.SystemClock

/**
 * Media volume (0..100 %) and the active output route name. Both are plain AudioManager reads
 * with no permission; the route is cached because it only changes when a device is plugged in.
 */
class AudioMonitor(context: Context) {

    private val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager

    private var route: String? = null
    private var routeAt = 0L

    fun sampleVolumePercent(): Int? {
        val m = am ?: return null
        return try {
            val max = m.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
            if (max <= 0) null
            else (m.getStreamVolume(AudioManager.STREAM_MUSIC) * 100f / max).toInt().coerceIn(0, 100)
        } catch (_: Throwable) {
            null
        }
    }

    fun sampleRoute(): String? {
        val now = SystemClock.elapsedRealtime()
        if (route != null && now - routeAt < ROUTE_TTL_MS) return route
        routeAt = now
        route = try {
            val devs = am?.getDevices(AudioManager.GET_DEVICES_OUTPUTS).orEmpty()
            val pick = devs.firstOrNull { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP }
                ?: devs.firstOrNull { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO }
                ?: devs.firstOrNull { it.type == AudioDeviceInfo.TYPE_USB_HEADSET || it.type == AudioDeviceInfo.TYPE_USB_DEVICE }
                ?: devs.firstOrNull { it.type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES || it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET }
            when {
                pick == null -> "Speaker"
                else -> pick.productName?.toString()?.takeIf { it.isNotBlank() } ?: "Headset"
            }
        } catch (_: Throwable) {
            null
        }
        return route
    }

    private companion object {
        const val ROUTE_TTL_MS = 5_000L
    }
}
