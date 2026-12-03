package com.airpods.monitor

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.bluetooth.BluetoothManager
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.util.Log

/**
 * 前台服务：持续被动扫描 AirPods BLE 广播，维护三端统一状态并做开合盖边沿提醒。
 */
class AirPodsMonitorService : Service() {

    companion object {
        private const val TAG = "AirPodsMonitorService"
        private const val MONITOR_CHANNEL_ID = "airpods_battery_monitor_v3"
        private const val ALERT_CHANNEL_ID = "airpods_lid_alert_v1"
        private const val MONITOR_NOTIFICATION_ID = 1001
        private const val ALERT_NOTIFICATION_ID = 1002
        private const val PREFS_NAME = "airpods_monitor_prefs"
        private const val KEY_SWAP_LEFT_RIGHT = "swap_left_right"
        // 超过 30 秒未收到广播仅静默重置边沿标志，保证下次开盖仍能提醒，不伪造合盖通知
        private const val EDGE_RESET_TIMEOUT_MS = 30_000L
        private const val DUAL_EAR_WAIT_MS = 800L

        @Volatile
        var isRunning: Boolean = false
            private set

        @Volatile
        var isScanning: Boolean = false
            private set

        @Volatile
        var latestBattery: AirPodsParser.AirPodsBattery? = null
            private set

        @Volatile
        var latestRssi: Int? = null
            private set

        @Volatile
        var lastUpdatedAtMs: Long? = null
            private set

        @Volatile
        var statusMessage: String = "未启动"
            private set

        @Volatile
        var rssiTrend: String = "--"
            private set

        @Volatile
        private var lastRawData: ByteArray? = null

        @Volatile
        private var activeInstance: AirPodsMonitorService? = null

        @Volatile
        private var activityBoost: Boolean = false

        @Volatile
        private var tileBoost: Boolean = false

        private val highRateRequested: Boolean
            get() = activityBoost || tileBoost

        private val rssiHistory = ArrayDeque<Pair<Long, Int>>()
        private var stateListener: (() -> Unit)? = null
        private val mainHandler = Handler(Looper.getMainLooper())

        private fun formatMonitorTitle(battery: AirPodsParser.AirPodsBattery): String =
            "${battery.modelName} · ${if (battery.isLidOpen) "开盖" else "合盖"}"

        fun setStateListener(listener: (() -> Unit)?) {
            stateListener = listener
        }

        fun setForegroundRadarBoost(enabled: Boolean) {
            activityBoost = enabled
            mainHandler.post { activeInstance?.applyScanMode(highRateRequested) }
        }

        fun setTileRadarBoost(enabled: Boolean) {
            tileBoost = enabled
            mainHandler.post { activeInstance?.applyScanMode(highRateRequested) }
        }

        fun isSwapEnabled(context: Context): Boolean =
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getBoolean(KEY_SWAP_LEFT_RIGHT, false)

        fun setSwapEnabled(context: Context, enabled: Boolean) {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_SWAP_LEFT_RIGHT, enabled)
                .apply()

            val raw = lastRawData ?: return
            val reparsed = AirPodsParser.parse(raw, swapLeftRight = enabled) ?: return
            latestBattery = reparsed
            if (isRunning) {
                activeInstance?.updateNotification(
                    title = formatMonitorTitle(reparsed),
                    content = AirPodsParser.formatSummary(reparsed)
                ) ?: context.getSystemService(NotificationManager::class.java)?.notify(
                    MONITOR_NOTIFICATION_ID,
                    buildMonitorNotification(
                        context = context,
                        title = formatMonitorTitle(reparsed),
                        content = AirPodsParser.formatSummary(reparsed)
                    )
                )
            }
            PodTileService.requestRefresh(context)
            notifyUi()
        }

        private fun notifyUi() {
            mainHandler.post { stateListener?.invoke() }
        }

        private fun buildMonitorNotification(
            context: Context,
            title: String,
            content: String
        ): Notification {
            val openIntent = Intent(context, MainActivity::class.java)
            val pendingIntent = PendingIntent.getActivity(
                context,
                0,
                openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            return Notification.Builder(context, MONITOR_CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_earbuds)
                .setContentTitle(title)
                .setContentText(content)
                .setGroup("airpods_monitor")
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setContentIntent(pendingIntent)
                .build()
        }

        private fun buildLidAlertNotification(
            context: Context,
            battery: AirPodsParser.AirPodsBattery,
            isOpen: Boolean
        ): Notification {
            val openIntent = Intent(context, MainActivity::class.java)
            val pendingIntent = PendingIntent.getActivity(
                context,
                1,
                openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val stateLabel = if (isOpen) "已开盖" else "已合盖"
            return Notification.Builder(context, ALERT_CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_earbuds)
                .setContentTitle("${battery.modelName} $stateLabel")
                .setContentText(AirPodsParser.formatSummary(battery))
                .setGroup("airpods_lid_alert")
                .setCategory(Notification.CATEGORY_STATUS)
                .setAutoCancel(true)
                .setContentIntent(pendingIntent)
                .build()
        }
    }

    private var scanner: BluetoothLeScanner? = null
    private var scanning = false
    private var scanningHighRate = false
    private var wasLidOpen = false
    private var lastPacketElapsedMs = 0L
    private var lastNotifyTitle: String? = null
    private var lastNotifyContent: String? = null
    private var pendingAlertBattery: AirPodsParser.AirPodsBattery? = null
    private val pendingAlertRunnable = Runnable { flushPendingAlert() }

    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            handleScanResult(result)
        }

        override fun onBatchScanResults(results: MutableList<ScanResult>) {
            for (result in results) {
                handleScanResult(result)
            }
        }

        override fun onScanFailed(errorCode: Int) {
            scanning = false
            isScanning = false
            scanningHighRate = false
            statusMessage = "BLE 扫描失败（错误码 $errorCode）"
            Log.e(TAG, statusMessage)
            updateNotification("AirPods 监听异常", statusMessage)
            PodTileService.requestRefresh(this@AirPodsMonitorService)
            notifyUi()
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        activeInstance = this
        ensureChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val initialText = latestBattery?.let { AirPodsParser.formatSummary(it) }
            ?: "正在等待开盖广播..."
        val initialTitle = latestBattery?.let { formatMonitorTitle(it) } ?: "AirPods 监听中"

        lastNotifyTitle = initialTitle
        lastNotifyContent = initialText

        try {
            startForeground(
                MONITOR_NOTIFICATION_ID,
                buildMonitorNotification(this, initialTitle, initialText),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
            )
        } catch (e: SecurityException) {
            statusMessage = "启动前台服务失败：缺少蓝牙或通知权限（${e.message}）"
            Log.e(TAG, statusMessage, e)
            isRunning = false
            isScanning = false
            PodTileService.requestRefresh(this)
            notifyUi()
            stopSelf()
            return START_NOT_STICKY
        }

        isRunning = true
        startBleScan()
        PodTileService.requestRefresh(this)
        notifyUi()
        return START_STICKY
    }

    override fun onDestroy() {
        activeInstance = null
        cancelPendingAlert()
        stopBleScan()
        isRunning = false
        isScanning = false
        lastNotifyTitle = null
        lastNotifyContent = null
        statusMessage = "已停止"
        PodTileService.requestRefresh(this)
        notifyUi()
        super.onDestroy()
    }

    private fun ensureChannel() {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        // 保活通道保持低打扰静默；开盖提醒单独走高优先级默认铃声通道，收到即弹横幅并响铃
        val monitorChannel = NotificationChannel(
            MONITOR_CHANNEL_ID,
            "后台监听保活",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "用于保持后台 BLE 扫描与最新电量常驻"
            setShowBadge(false)
        }
        val alertChannel = NotificationChannel(
            ALERT_CHANNEL_ID,
            "开合盖电量提醒",
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = "开盖或合盖时弹出顶部横幅并播放系统提示音"
            setShowBadge(false)
        }
        nm.createNotificationChannel(monitorChannel)
        nm.createNotificationChannel(alertChannel)
    }

    private fun applyScanMode(highRate: Boolean) {
        if (!isRunning || (scanning && scanningHighRate == highRate)) return
        stopBleScan()
        startBleScan()
        PodTileService.requestRefresh(this)
        notifyUi()
    }

    private fun startBleScan() {
        if (scanning) return

        val btManager = getSystemService(BluetoothManager::class.java)
        val adapter = btManager?.adapter
        if (adapter == null || !adapter.isEnabled) {
            isScanning = false
            scanningHighRate = false
            statusMessage = "蓝牙未开启，请先打开系统蓝牙"
            updateNotification("AirPods 监听暂停", statusMessage)
            return
        }

        val leScanner = adapter.bluetoothLeScanner
        if (leScanner == null) {
            isScanning = false
            scanningHighRate = false
            statusMessage = "无法获取 BLE 扫描器（请检查蓝牙状态）"
            updateNotification("AirPods 监听异常", statusMessage)
            return
        }

        val filter = ScanFilter.Builder()
            .setManufacturerData(
                AirPodsParser.APPLE_MANUFACTURER_ID,
                byteArrayOf(0x07, 0x19),
                byteArrayOf(0xFF.toByte(), 0xFF.toByte())
            )
            .build()

        val highRate = highRateRequested
        val scanMode = if (highRate) {
            ScanSettings.SCAN_MODE_LOW_LATENCY
        } else {
            ScanSettings.SCAN_MODE_BALANCED
        }
        val settings = ScanSettings.Builder()
            .setScanMode(scanMode)
            .setMatchMode(ScanSettings.MATCH_MODE_AGGRESSIVE)
            .setCallbackType(ScanSettings.CALLBACK_TYPE_ALL_MATCHES)
            .setReportDelay(0L)
            .build()

        try {
            leScanner.startScan(listOf(filter), settings, scanCallback)
            scanner = leScanner
            scanning = true
            isScanning = true
            scanningHighRate = highRate
            statusMessage = "监听中（等待开盖广播）"
        } catch (e: SecurityException) {
            isScanning = false
            scanningHighRate = false
            statusMessage = "BLE 扫描缺少权限（${e.message}）"
            Log.e(TAG, statusMessage, e)
            updateNotification("AirPods 监听受限", statusMessage)
        }
    }

    private fun stopBleScan() {
        scanningHighRate = false
        isScanning = false
        if (!scanning) return
        val activeScanner = scanner
        scanning = false
        scanner = null
        try {
            activeScanner?.stopScan(scanCallback)
        } catch (e: SecurityException) {
            Log.w(TAG, "停止扫描时权限不足: ${e.message}")
        } catch (e: Exception) {
            Log.w(TAG, "停止扫描异常: ${e.message}")
        }
    }

    private fun handleScanResult(result: ScanResult) {
        val data = result.scanRecord
            ?.getManufacturerSpecificData(AirPodsParser.APPLE_MANUFACTURER_ID)
            ?.copyOf()
            ?: return
        val rssi = result.rssi
        // 统一切回主线程处理状态机，避免扫描回调线程与 0.8s 延时回调竞态
        mainHandler.post { processScanResult(data, rssi) }
    }

    private fun processScanResult(data: ByteArray, rssi: Int) {
        val swap = isSwapEnabled(this)
        val parsed = AirPodsParser.parse(data, swapLeftRight = swap) ?: return

        val nowElapsed = SystemClock.elapsedRealtime()
        if (lastPacketElapsedMs > 0L && nowElapsed - lastPacketElapsedMs > EDGE_RESET_TIMEOUT_MS) {
            wasLidOpen = false
            cancelPendingAlert()
        }
        lastPacketElapsedMs = nowElapsed

        lastRawData = data
        latestBattery = parsed
        latestRssi = rssi
        lastUpdatedAtMs = System.currentTimeMillis()
        updateRssiTrend(nowElapsed, rssi)

        updateNotification(formatMonitorTitle(parsed), AirPodsParser.formatSummary(parsed))

        statusMessage = when {
            !parsed.isLidOpen -> {
                val shouldAlertClose = wasLidOpen && parsed.casePercent != null
                wasLidOpen = false
                cancelPendingAlert()
                if (shouldAlertClose) {
                    sendLidAlert(parsed, isOpen = false)
                    "已收到广播（RSSI $rssi dBm · 已发合盖通知）"
                } else {
                    "已收到广播（RSSI $rssi dBm · 合盖/耳外）"
                }
            }
            rssi < AirPodsParser.RSSI_POPUP_THRESHOLD -> {
                "已收到广播（RSSI $rssi dBm < ${AirPodsParser.RSSI_POPUP_THRESHOLD}，未弹提醒）"
            }
            !wasLidOpen -> {
                wasLidOpen = true
                if (parsed.leftPercent != null && parsed.rightPercent != null) {
                    sendLidAlert(parsed, isOpen = true)
                    "已收到广播（RSSI $rssi dBm · 已发开盖通知）"
                } else {
                    // 首包只带单耳时最多等 0.8 秒，尽量等另一只耳机唤醒后再发通知
                    schedulePendingAlert(parsed)
                    "已收到广播（RSSI $rssi dBm · 等待双耳数据）"
                }
            }
            pendingAlertBattery != null -> {
                pendingAlertBattery = parsed
                if (parsed.leftPercent != null && parsed.rightPercent != null) {
                    cancelPendingAlert()
                    sendLidAlert(parsed, isOpen = true)
                    "已收到广播（RSSI $rssi dBm · 已发开盖通知）"
                } else {
                    "已收到广播（RSSI $rssi dBm · 等待双耳数据）"
                }
            }
            else -> {
                "已收到广播（RSSI $rssi dBm · 本次开盖已提醒）"
            }
        }

        PodTileService.requestRefresh(this)
        notifyUi()
    }

    private fun schedulePendingAlert(battery: AirPodsParser.AirPodsBattery) {
        mainHandler.removeCallbacks(pendingAlertRunnable)
        pendingAlertBattery = battery
        mainHandler.postDelayed(pendingAlertRunnable, DUAL_EAR_WAIT_MS)
    }

    private fun cancelPendingAlert() {
        mainHandler.removeCallbacks(pendingAlertRunnable)
        pendingAlertBattery = null
    }

    private fun flushPendingAlert() {
        val battery = pendingAlertBattery ?: return
        pendingAlertBattery = null
        sendLidAlert(battery, isOpen = true)
        statusMessage = "已收到广播（已发开盖通知）"
        PodTileService.requestRefresh(this)
        notifyUi()
    }

    private fun sendLidAlert(battery: AirPodsParser.AirPodsBattery, isOpen: Boolean) {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        // 先清同 ID 旧提醒再发出，保证每次开/合盖都能重新响铃弹横幅
        nm.cancel(ALERT_NOTIFICATION_ID)
        nm.notify(ALERT_NOTIFICATION_ID, buildLidAlertNotification(this, battery, isOpen))
    }

    private fun updateRssiTrend(nowElapsed: Long, rssi: Int) {
        while (rssiHistory.isNotEmpty() && nowElapsed - rssiHistory.first().first > 15_000L) {
            rssiHistory.removeFirst()
        }
        if (rssiHistory.size >= 8) rssiHistory.removeFirst()
        rssiHistory.addLast(nowElapsed to rssi)

        if (rssiHistory.size < 3) {
            rssiTrend = "→ 采样中"
            return
        }
        val split = rssiHistory.size / 2
        val olderAvg = rssiHistory.take(split).map { it.second }.average()
        val newerAvg = rssiHistory.drop(split).map { it.second }.average()
        val diff = newerAvg - olderAvg
        rssiTrend = when {
            diff >= 3.0 -> "↑ 正在靠近"
            diff <= -3.0 -> "↓ 正在远离"
            else -> "→ 距离稳定"
        }
    }

    private fun updateNotification(title: String, content: String) {
        // 内容无变化时不重复调用 notify，避免高频重复广播触发系统通知限流并拖慢合盖更新
        if (title == lastNotifyTitle && content == lastNotifyContent) return
        lastNotifyTitle = title
        lastNotifyContent = content
        val nm = getSystemService(NotificationManager::class.java) ?: return
        nm.notify(MONITOR_NOTIFICATION_ID, buildMonitorNotification(this, title, content))
    }
}
