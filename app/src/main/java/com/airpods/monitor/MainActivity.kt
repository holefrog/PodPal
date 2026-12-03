package com.airpods.monitor

import android.Manifest
import android.app.Activity
import android.bluetooth.BluetoothManager
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.ViewGroup
import android.view.Window
import android.view.WindowInsets
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 主界面：权限引导、前台监听启停、最新电量/原始 hex 核对、测试弹窗及左右互换开关。
 */
class MainActivity : Activity() {

    companion object {
        private const val REQ_PERMISSIONS = 100
    }

    private lateinit var statusView: TextView
    private lateinit var batteryView: TextView
    private lateinit var rawHexView: TextView
    private lateinit var traceView: TextView
    private lateinit var toggleButton: Button
    private lateinit var overlayButton: Button
    private lateinit var swapSwitch: Switch

    private val timeFormat = SimpleDateFormat("HH:mm:ss", Locale.getDefault())

    override fun onCreate(savedInstanceState: Bundle?) {
        requestWindowFeature(Window.FEATURE_NO_TITLE)
        super.onCreate(savedInstanceState)
        buildUi()
    }

    override fun onStart() {
        super.onStart()
        AirPodsMonitorService.setStateListener { renderState() }
    }

    override fun onResume() {
        super.onResume()
        renderState()
    }

    override fun onStop() {
        AirPodsMonitorService.setStateListener(null)
        super.onStop()
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != REQ_PERMISSIONS) return

        if (hasRequiredPermissions()) {
            startMonitorService()
        } else {
            Toast.makeText(this, "请授予蓝牙、精确定位与通知权限后再启动监听", Toast.LENGTH_LONG).show()
            renderState()
        }
    }

    private fun buildUi() {
        val pad = dp(18)
        val gap = dp(12)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }

        val title = TextView(this).apply {
            text = "AirPods 2 电量监听"
            textSize = 22f
            typeface = Typeface.DEFAULT_BOLD
        }

        statusView = TextView(this).apply {
            textSize = 14f
            setPadding(0, gap, 0, 0)
        }

        batteryView = TextView(this).apply {
            textSize = 18f
            typeface = Typeface.DEFAULT_BOLD
            setPadding(0, gap, 0, 0)
        }

        rawHexView = TextView(this).apply {
            textSize = 12f
            typeface = Typeface.MONOSPACE
            setPadding(0, dp(8), 0, dp(8))
        }

        traceView = TextView(this).apply {
            textSize = 12f
            typeface = Typeface.MONOSPACE
            setPadding(0, 0, 0, gap)
        }

        toggleButton = Button(this).apply {
            setOnClickListener { onToggleMonitor() }
        }

        overlayButton = Button(this).apply {
            setOnClickListener { openOverlaySettings() }
        }

        val testPopupButton = Button(this).apply {
            text = "测试弹窗"
            setOnClickListener { triggerTestPopup() }
        }

        swapSwitch = Switch(this).apply {
            text = "左右互换（实测左右反了再开启）"
            textSize = 15f
            isChecked = AirPodsMonitorService.isSwapEnabled(this@MainActivity)
            setPadding(0, gap, 0, gap)
            setOnCheckedChangeListener { _, isChecked ->
                AirPodsMonitorService.setSwapEnabled(this@MainActivity, isChecked)
            }
        }

        val hint = TextView(this).apply {
            text = "提示：手机需同时开启蓝牙与系统定位总开关；开盖时距离手机 1 米内（RSSI ≥ -60 dBm）自动弹窗。"
            textSize = 12f
            setPadding(0, dp(8), 0, 0)
        }

        root.addView(title)
        root.addView(statusView)
        root.addView(batteryView)
        root.addView(rawHexView)
        root.addView(traceView)
        root.addView(toggleButton, buttonParams(gap))
        root.addView(overlayButton, buttonParams(gap))
        root.addView(testPopupButton, buttonParams(gap))
        root.addView(swapSwitch)
        root.addView(hint)

        val scrollView = ScrollView(this).apply {
            addView(root)
            // Android 15+ 默认强制 Edge-to-Edge，需手动避开状态栏与导航栏安全区
            setOnApplyWindowInsetsListener { _, insets ->
                val bars = insets.getInsets(
                    WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()
                )
                root.setPadding(pad + bars.left, pad + bars.top, pad + bars.right, pad + bars.bottom)
                insets
            }
        }
        setContentView(scrollView)
        scrollView.requestApplyInsets()
    }

    private fun buttonParams(topMargin: Int): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            this.topMargin = topMargin
        }

    private fun onToggleMonitor() {
        if (AirPodsMonitorService.isRunning) {
            stopService(Intent(this, AirPodsMonitorService::class.java))
            return
        }

        if (!hasRequiredPermissions()) {
            requestPermissions(requiredPermissions().toTypedArray(), REQ_PERMISSIONS)
            return
        }

        val btEnabled = getSystemService(BluetoothManager::class.java)?.adapter?.isEnabled == true
        if (!btEnabled) {
            Toast.makeText(this, "系统蓝牙未开启，请先打开蓝牙", Toast.LENGTH_SHORT).show()
        }
        startMonitorService()
    }

    private fun startMonitorService() {
        val intent = Intent(this, AirPodsMonitorService::class.java)
        startForegroundService(intent)
        renderState()
    }

    private fun openOverlaySettings() {
        val intent = Intent(
            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            Uri.parse("package:$packageName")
        )
        startActivity(intent)
    }

    private fun triggerTestPopup() {
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "请先点「去开悬浮窗权限」允许在其他应用上层显示", Toast.LENGTH_LONG).show()
            return
        }
        BatteryPopup.show(
            this,
            AirPodsParser.AirPodsBattery(
                modelName = "AirPods 2（测试）",
                leftPercent = 80,
                rightPercent = 90,
                casePercent = 60,
                isLidOpen = true,
                rawHex = ""
            )
        )
    }

    private fun renderState() {
        val running = AirPodsMonitorService.isRunning
        val overlayGranted = Settings.canDrawOverlays(this)
        val battery = AirPodsMonitorService.latestBattery
        val rssi = AirPodsMonitorService.latestRssi
        val updatedAt = AirPodsMonitorService.lastUpdatedAtMs

        toggleButton.text = if (running) "停止监听" else "开始监听"
        overlayButton.text = if (overlayGranted) "悬浮窗权限：已开启" else "去开悬浮窗权限"

        val stateLine = if (running) "服务状态：${AirPodsMonitorService.statusMessage}" else "服务状态：未运行"
        val rssiText = rssi?.let { "${it} dBm" } ?: "--"
        val timeText = updatedAt?.let { timeFormat.format(Date(it)) } ?: "--"
        val lidText = when (battery?.isLidOpen) {
            true -> "开盖"
            false -> "合盖"
            null -> "--"
        }
        statusView.text = "$stateLine\n悬浮窗权限：${if (overlayGranted) "已允许" else "未允许"} · 盒盖：$lidText · RSSI：$rssiText · 更新：$timeText"

        batteryView.text = if (battery != null) {
            "${battery.modelName}：${AirPodsParser.formatSummary(battery)}"
        } else {
            "最新电量：暂无数据（打开盒盖靠近手机）"
        }

        rawHexView.text = "原始报文（27 字节）：\n${battery?.rawHex ?: "--"}"
        traceView.text = "字节变化记录（开/合盖抓包用）：\n${AirPodsMonitorService.recentByteTrace}"
    }

    private fun requiredPermissions(): List<String> {
        val perms = mutableListOf(
            Manifest.permission.BLUETOOTH_SCAN,
            Manifest.permission.BLUETOOTH_CONNECT,
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            perms.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        return perms
    }

    private fun hasRequiredPermissions(): Boolean =
        requiredPermissions().all { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()
}
