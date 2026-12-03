package com.airpods.monitor

/**
 * AirPods BLE 厂商广播帧（Apple 0x004C）纯 Kotlin 解析器，与 Android 系统界面/服务解耦。
 */
object AirPodsParser {

    const val APPLE_MANUFACTURER_ID = 0x004C
    const val RSSI_POPUP_THRESHOLD = -68
    private const val MIN_PACKET_LENGTH = 27

    // 当前只收录已核实协议的型号，避免邻居的其他 Apple 设备广播误触发弹窗
    val MODEL_NAMES: Map<Int, String> = mapOf(
        0x0F20 to "AirPods 2"
    )

    data class AirPodsBattery(
        val modelName: String,
        val leftPercent: Int?,
        val rightPercent: Int?,
        val casePercent: Int?,
        val isLidOpen: Boolean,
        val rawHex: String
    )

    fun parse(data: ByteArray, swapLeftRight: Boolean = false): AirPodsBattery? {
        if (data.size < MIN_PACKET_LENGTH) return null

        val type = data[0].toInt() and 0xFF
        val length = data[1].toInt() and 0xFF
        if (type != 0x07 || length != 0x19) return null

        val modelId = ((data[3].toInt() and 0xFF) shl 8) or (data[4].toInt() and 0xFF)
        val modelName = MODEL_NAMES[modelId] ?: return null

        val status = data[5].toInt() and 0xFF
        // 协议约定 bit5 决定数据包内左右耳 nibble 是否对调
        val packetFlipped = (status and 0x20) != 0

        val earbudsByte = data[6].toInt() and 0xFF
        val highNibble = (earbudsByte ushr 4) and 0x0F
        val lowNibble = earbudsByte and 0x0F

        var left = nibbleToPercent(if (packetFlipped) lowNibble else highNibble)
        var right = nibbleToPercent(if (packetFlipped) highNibble else lowNibble)
        if (swapLeftRight) {
            val tmp = left
            left = right
            right = tmp
        }

        val caseNibble = data[7].toInt() and 0x0F
        val caseBattery = nibbleToPercent(caseNibble)

        val lidByte = data[8].toInt() and 0xFF
        // 实测 AirPods 2：bit3 为 0 表示开盖（如 0x01），为 1 表示合盖（如 0x08/0x09）；且需带盒电量以排除仅耳机在耳外广播
        val isLidOpen = (lidByte and 0x08) == 0 && caseBattery != null

        val rawHex = buildString(MIN_PACKET_LENGTH * 3) {
            for (i in 0 until MIN_PACKET_LENGTH) {
                if (i > 0) append(' ')
                append("%02X".format(data[i].toInt() and 0xFF))
            }
        }

        return AirPodsBattery(
            modelName = modelName,
            leftPercent = left,
            rightPercent = right,
            casePercent = caseBattery,
            isLidOpen = isLidOpen,
            rawHex = rawHex
        )
    }

    fun formatPercent(percent: Int?): String = if (percent != null) "${percent}%" else "--"

    fun formatSummary(battery: AirPodsBattery): String =
        "左 ${formatPercent(battery.leftPercent)} · 右 ${formatPercent(battery.rightPercent)} · 盒 ${formatPercent(battery.casePercent)}"

    private fun nibbleToPercent(nibble: Int): Int? =
        if (nibble in 0..10) nibble * 10 else null
}
