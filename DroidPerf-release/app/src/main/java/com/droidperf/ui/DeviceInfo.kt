package com.droidperf.ui

import android.os.Build

/** Human-readable device / SoC names for the header bar. Every lookup is best-effort. */
object DeviceInfo {

    private fun prop(key: String): String? = runCatching {
        val cls = Class.forName("android.os.SystemProperties")
        val get = cls.getMethod("get", String::class.java, String::class.java)
        (get.invoke(null, key, "") as? String)?.trim()?.takeIf { it.isNotEmpty() }
    }.getOrNull()

    /** Marketing name (e.g. "POCO F7") when the ROM exposes it, else manufacturer + model. */
    fun deviceName(): String {
        val market = listOf(
            "ro.product.marketname",
            "ro.product.vendor.marketname",
            "ro.product.odm.marketname",
            "ro.product.system.marketname",
        ).firstNotNullOfOrNull { prop(it) }
        if (market != null) return market
        val maker = Build.MANUFACTURER.orEmpty().replaceFirstChar { it.uppercase() }
        val model = Build.MODEL.orEmpty()
        return if (model.startsWith(maker, ignoreCase = true)) model else "$maker $model".trim()
    }

    private val socByModel = mapOf(
        "SM8850" to "Snapdragon 8 Elite Gen 5",
        "SM8750" to "Snapdragon 8 Elite",
        "SM8735" to "Snapdragon 8s Gen 4",
        "SM8650" to "Snapdragon 8 Gen 3",
        "SM8635" to "Snapdragon 8s Gen 3",
        "SM8550" to "Snapdragon 8 Gen 2",
        "SM8475" to "Snapdragon 8+ Gen 1",
        "SM8450" to "Snapdragon 8 Gen 1",
        "SM7675" to "Snapdragon 7+ Gen 3",
        "SM7550" to "Snapdragon 7 Gen 3",
    )

    // Qualcomm platform code names reported in Build.BOARD / ro.board.platform.
    private val socByBoard = mapOf(
        "canoe" to "Snapdragon 8 Elite Gen 5",
        "sun" to "Snapdragon 8 Elite",
        "tuna" to "Snapdragon 8s Gen 4",
        "pineapple" to "Snapdragon 8 Gen 3",
        "kalama" to "Snapdragon 8 Gen 2",
        "taro" to "Snapdragon 8 Gen 1",
        "crow" to "Snapdragon 7+ Gen 3",
    )

    fun socName(fallback: String): String {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            socByModel[Build.SOC_MODEL.orEmpty().uppercase()]?.let { return it }
        }
        val board = (prop("ro.board.platform") ?: Build.BOARD.orEmpty()).lowercase()
        socByBoard[board]?.let { return it }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val maker = Build.SOC_MANUFACTURER.orEmpty()
            val model = Build.SOC_MODEL.orEmpty()
            if (model.isNotBlank() && model != Build.UNKNOWN) return "$maker $model".trim()
        }
        return fallback.ifBlank { Build.HARDWARE.orEmpty() }
    }
}
