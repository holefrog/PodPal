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
import android.provider.Settings
import android.util.Log

/**
 * 前台服务：持续被动扫描 AirPods BLE 广播，维护常驻电量通知并做开盖边沿弹窗触发。
 */
class AirPodsMonitorService : Service() {

    companion object {
        private const val TAG = "AirPodsMonitorService"
        private const val CHANNEL_ID = "airpods_battery_monitor_v3"
        private val LEGACY_CHANNEL_IDS = listOf(
            "airpods_battery_monitor",
            "airpods_battery_monitor_v2"
        )
        private const val NOTIFICATION_ID = 1001
        private const val PREFS_NAME = "airpods_monitor_prefs"
        private const val KEY_SWAP_LEFT_RIGHT = "swap_left_right"
        // 超过 15 秒未收到广播说明盒子已合盖或休眠，重置开盖边沿状态以备下次开盖弹出
        private const val LID_RESET_TIMEOUT_MS = 15_000L

        @Volatile
        var isRunning: Boolean = false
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
        private var highRateRequested: Boolean = false

        private val rssiHistory = ArrayDeque<Pair<Long, Int>>()
        private var stateListener: (() -> Unit)? = null
        private val mainHandler = Handler(Looper.getMainLooper())

        fun setStateListener(listener: (() -> Unit)?) {
            stateListener = listener
        }

        fun setForegroundRadarBoost(enabled: Boolean) {
            highRateRequested = enabled
            mainHandler.post { activeInstance?.applyScanMode(enabled) }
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
                val nm = context.getSystemService(NotificationManager::class.java)
                nm?.notify(
                    NOTIFICATION_ID,
                    buildNotificationStatic(
                        context = context,
                        title = reparsed.modelName,
                        content = AirPodsParser.formatSummary(reparsed)
                    )
                )
            }
            notifyUi()
        }

        private fun notifyUi() {
            mainHandler.post { stateListener?.invoke() }
        }

        private fun buildNotificationStatic(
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
            return Notification.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_earbuds)
                .setContentTitle(title)
                .setContentText(content)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setContentIntent(pendingIntent)
                .build()
        }
    }

    private var scanner: BluetoothLeScanner? = null
    private var scanning = false
    private var scanningHighRate = false
    private var wasLidOpen = false
    private var lastPacketElapsedMs = 0L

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
            statusMessage = "BLE 扫描失败（错误码 $errorCode）"
            Log.e(TAG, statusMessage)
            updateNotification("AirPods 监听异常", statusMessage)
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
        val initialTitle = latestBattery?.modelName ?: "AirPods 电量监听中"

        try {
            startForeground(
                NOTIFICATION_ID,
                buildNotificationStatic(this, initialTitle, initialText),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
            )
        } catch (e: SecurityException) {
            statusMessage = "启动前台服务失败：缺少蓝牙或通知权限（${e.message}）"
            Log.e(TAG, statusMessage, e)
            isRunning = false
            notifyUi()
            stopSelf()
            return START_NOT_STICKY
        }

        isRunning = true
        startBleScan()
        notifyUi()
        return START_STICKY
    }

    override fun onDestroy() {
        activeInstance = null
        stopBleScan()
        isRunning = false
        statusMessage = "已停止"
        notifyUi()
        super.onDestroy()
    }

    private fun ensureChannel() {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        for (oldId in LEGACY_CHANNEL_IDS) {
            nm.deleteNotificationChannel(oldId)
        }
        // 使用 IMPORTANCE_HIGH + 无声无震动，避免被系统归入 Silent 静默区，同时保持常驻不打扰
        val channel = NotificationChannel(
            CHANNEL_ID,
            "AirPods 电量监听",
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = "后台被动监听 AirPods 开盖广播并常驻显示最近一次电量"
            setSound(null, null)
            enableVibration(false)
            setShowBadge(false)
        }
        nm.createNotificationChannel(channel)
    }

    private fun applyScanMode(highRate: Boolean) {
        if (!isRunning || scanningHighRate == highRate) return
        stopBleScan()
        startBleScan()
    }

    private fun startBleScan() {
        if (scanning) return

        val btManager = getSystemService(BluetoothManager::class.java)
        val adapter = btManager?.adapter
        if (adapter == null || !adapter.isEnabled) {
            statusMessage = "蓝牙未开启，请先打开系统蓝牙"
            updateNotification("AirPods 监听暂停", statusMessage)
            return
        }

        val leScanner = adapter.bluetoothLeScanner
        if (leScanner == null) {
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
            .build()

        try {
            leScanner.startScan(listOf(filter), settings, scanCallback)
            scanner = leScanner
            scanning = true
            scanningHighRate = highRate
            statusMessage = "监听中（等待开盖广播）"
        } catch (e: SecurityException) {
            statusMessage = "BLE 扫描缺少权限（${e.message}）"
            Log.e(TAG, statusMessage, e)
            updateNotification("AirPods 监听受限", statusMessage)
        }
    }

    private fun stopBleScan() {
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
            ?: return

        val swap = isSwapEnabled(this)
        val parsed = AirPodsParser.parse(data, swapLeftRight = swap) ?: return

        val nowElapsed = SystemClock.elapsedRealtime()
        if (lastPacketElapsedMs > 0L && nowElapsed - lastPacketElapsedMs > LID_RESET_TIMEOUT_MS) {
            wasLidOpen = false
        }
        lastPacketElapsedMs = nowElapsed

        lastRawData = data.copyOf()
        latestBattery = parsed
        latestRssi = result.rssi
        lastUpdatedAtMs = System.currentTimeMillis()
        updateRssiTrend(nowElapsed, result.rssi)

        updateNotification(parsed.modelName, AirPodsParser.formatSummary(parsed))

        statusMessage = when {
            !parsed.isLidOpen -> {
                wasLidOpen = false
                "已收到广播（RSSI ${result.rssi} dBm · 合盖/耳外）"
            }
            !Settings.canDrawOverlays(this) -> {
                "已收到广播（RSSI ${result.rssi} dBm · 未授悬浮窗权限）"
            }
            result.rssi < AirPodsParser.RSSI_POPUP_THRESHOLD -> {
                "已收到广播（RSSI ${result.rssi} dBm < ${AirPodsParser.RSSI_POPUP_THRESHOLD}，未弹窗）"
            }
            wasLidOpen -> {
                "已收到广播（RSSI ${result.rssi} dBm · 本次开盖已弹过）"
            }
            else -> {
                // 仅在开盖边沿且近场阈值内触发弹窗，避免亮屏期间连续重弹
                wasLidOpen = true
                BatteryPopup.show(this, parsed) { err ->
                    statusMessage = "已收到广播（RSSI ${result.rssi} dBm · $err）"
                    notifyUi()
                }
                "已收到广播（RSSI ${result.rssi} dBm · 已触发弹窗）"
            }
        }

        notifyUi()
    }

    private fun updateRssiTrend(nowElapsed: Long, rssi: Int) {
        synchronized(rssiHistory) {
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
    }

    private fun updateNotification(title: String, content: String) {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        nm.notify(NOTIFICATION_ID, buildNotificationStatic(this, title, content))
    }
}
