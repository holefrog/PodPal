package com.airpods.monitor

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService

/**
 * 下拉快捷设置磁贴：在系统快捷面板显示左/右/盒紧凑电量，点击打开 PodPal 主界面。
 */
class PodTileService : TileService() {

    companion object {
        private val mainHandler = Handler(Looper.getMainLooper())

        @Volatile
        private var activeTile: PodTileService? = null

        @Volatile
        private var lastTileKey: String? = null

        fun requestRefresh(context: Context) {
            val key = currentTileKey()
            if (key == lastTileKey) return
            lastTileKey = key

            val live = activeTile
            if (live != null) {
                mainHandler.post { activeTile?.refreshTile() }
                return
            }
            val app = context.applicationContext
            requestListeningState(app, ComponentName(app, PodTileService::class.java))
        }

        private fun currentTileKey(): String {
            val running = AirPodsMonitorService.isRunning
            val scanning = AirPodsMonitorService.isScanning
            val battery = AirPodsMonitorService.latestBattery
            return "$running|$scanning|${battery?.leftPercent}|${battery?.rightPercent}|${battery?.casePercent}|${battery?.isLidOpen}|${battery?.modelName}"
        }
    }

    override fun onStartListening() {
        super.onStartListening()
        activeTile = this
        // 展开快捷面板期间切至低延迟扫描，缩短合盖状态同步延迟
        AirPodsMonitorService.setTileRadarBoost(true)
        refreshTile()
    }

    override fun onStopListening() {
        if (activeTile === this) {
            activeTile = null
        }
        AirPodsMonitorService.setTileRadarBoost(false)
        super.onStopListening()
    }

    override fun onClick() {
        super.onClick()
        val intent = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val pending = PendingIntent.getActivity(
                this,
                0,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            startActivityAndCollapse(pending)
        } else {
            @Suppress("DEPRECATION")
            startActivityAndCollapse(intent)
        }
    }

    private fun refreshTile() {
        val tile = qsTile ?: return
        val running = AirPodsMonitorService.isRunning
        val scanning = AirPodsMonitorService.isScanning
        val battery = AirPodsMonitorService.latestBattery
        lastTileKey = currentTileKey()

        tile.icon = Icon.createWithResource(this, R.drawable.ic_earbuds)
        tile.state = if (running && scanning) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.label = if (battery != null) {
            "左${shortPct(battery.leftPercent)} 右${shortPct(battery.rightPercent)} 盒${shortPct(battery.casePercent)}"
        } else {
            getString(R.string.app_name)
        }
        tile.subtitle = when {
            !running && battery == null -> "未启动"
            !running && battery != null -> "已停 · 最近"
            running && !scanning -> "扫描暂停"
            running && battery == null -> "等待广播"
            battery != null && battery.isLidOpen -> "开盖 · ${battery.modelName}"
            battery != null -> "合盖 · ${battery.modelName}"
            else -> ""
        }
        tile.updateTile()
    }

    private fun shortPct(percent: Int?): String = percent?.toString() ?: "--"
}
