package com.airpods.monitor

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.bluetooth.BluetoothManager
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowInsets
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 主界面：权限引导、监听启停、双耳/充电盒图标卡片（点击发寻物音）、RSSI 近场雷达、原始 hex 及左右互换开关。
 */
class MainActivity : Activity() {

    companion object {
        private const val REQ_PERMISSIONS = 100
        private const val TICK_INTERVAL_MS = 1_000L
        private const val RADAR_STALE_MS = 8_000L
    }

    private lateinit var statusView: TextView
    private lateinit var cardContainer: FrameLayout
    private lateinit var stopToneButton: Button
    private lateinit var radarBar: ProgressBar
    private lateinit var radarTextView: TextView
    private lateinit var rawHexView: TextView
    private lateinit var toggleButton: Button
    private lateinit var overlayButton: Button
    private lateinit var swapSwitch: Switch

    private var lastCardKey: String? = null
    private val timeFormat = SimpleDateFormat("HH:mm:ss", Locale.getDefault())
    private val uiHandler = Handler(Looper.getMainLooper())
    private val tickRunnable = object : Runnable {
        override fun run() {
            renderDynamic()
            uiHandler.postDelayed(this, TICK_INTERVAL_MS)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        requestWindowFeature(Window.FEATURE_NO_TITLE)
        super.onCreate(savedInstanceState)
        buildUi()
    }

    override fun onStart() {
        super.onStart()
        AirPodsMonitorService.setStateListener { renderState() }
        FinderTonePlayer.setStateListener { renderState() }
        AirPodsMonitorService.setForegroundRadarBoost(true)
        uiHandler.post(tickRunnable)
    }

    override fun onResume() {
        super.onResume()
        renderState()
    }

    override fun onStop() {
        uiHandler.removeCallbacks(tickRunnable)
        AirPodsMonitorService.setForegroundRadarBoost(false)
        AirPodsMonitorService.setStateListener(null)
        FinderTonePlayer.setStateListener(null)
        super.onStop()
    }

    override fun onDestroy() {
        FinderTonePlayer.stop(this)
        super.onDestroy()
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
            Toast.makeText(this, "请授予蓝牙与精确定位权限后再启动监听", Toast.LENGTH_LONG).show()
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
            text = "AirPods 2 电量监听 ${appVersionLabel()}"
            textSize = 22f
            typeface = Typeface.DEFAULT_BOLD
        }

        statusView = TextView(this).apply {
            textSize = 14f
            setPadding(0, gap, 0, gap)
        }

        cardContainer = FrameLayout(this)

        stopToneButton = Button(this).apply {
            visibility = View.GONE
            setOnClickListener { FinderTonePlayer.stop(this@MainActivity) }
        }

        val radarCard = buildRadarCard()

        rawHexView = TextView(this).apply {
            textSize = 12f
            typeface = Typeface.MONOSPACE
            setPadding(0, gap, 0, gap)
        }

        toggleButton = Button(this).apply {
            setOnClickListener { onToggleMonitor() }
        }

        overlayButton = Button(this).apply {
            setOnClickListener { openOverlaySettings() }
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
            text = "提示：手机需同时开启蓝牙与系统定位总开关；默认不占通知栏，开盖近场（RSSI ≥ ${AirPodsParser.RSSI_POPUP_THRESHOLD} dBm）仅弹悬浮窗。"
            textSize = 12f
            setPadding(0, dp(8), 0, 0)
        }

        root.addView(title)
        root.addView(statusView)
        root.addView(cardContainer, buttonParams(0))
        root.addView(stopToneButton, buttonParams(dp(8)))
        root.addView(radarCard, buttonParams(gap))
        root.addView(rawHexView)
        root.addView(toggleButton, buttonParams(gap))
        root.addView(overlayButton, buttonParams(gap))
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

    private fun buildRadarCard(): View {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val pad = dp(14)
            setPadding(pad, pad, pad, pad)
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#EB202124"))
                cornerRadius = dp(16).toFloat()
            }
        }

        val header = TextView(this).apply {
            text = "RSSI 近场雷达"
            textSize = 14f
            setTextColor(Color.WHITE)
            typeface = Typeface.DEFAULT_BOLD
        }

        radarBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progress = 0
            progressTintList = ColorStateList.valueOf(Color.parseColor("#8AB4F8"))
            setPadding(0, dp(8), 0, dp(6))
        }

        radarTextView = TextView(this).apply {
            textSize = 13f
            setTextColor(Color.parseColor("#BDC1C6"))
        }

        card.addView(header)
        card.addView(radarBar)
        card.addView(radarTextView)
        return card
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

    private fun onEarbudClick(channel: FinderTonePlayer.Channel) {
        if (FinderTonePlayer.isPlaying) {
            FinderTonePlayer.stop(this)
            return
        }

        if (!FinderTonePlayer.hasConnectedBluetoothAudio(this)) {
            Toast.makeText(this, "未检测到已连接的蓝牙耳机，已拦截手机外放", Toast.LENGTH_LONG).show()
            return
        }

        AlertDialog.Builder(this)
            .setTitle("播放${channel.label}寻物音")
            .setMessage(
                "即将把蓝牙媒体音量临时调至最大，连续播放 10 秒变调脉冲音（结束后自动恢复原音量）。\n\n" +
                    "请确认耳机未戴在耳朵上！"
            )
            .setPositiveButton("确定发声") { _, _ ->
                FinderTonePlayer.start(this, channel) { err ->
                    Toast.makeText(this, err, Toast.LENGTH_LONG).show()
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun renderState() {
        val running = AirPodsMonitorService.isRunning
        val overlayGranted = Settings.canDrawOverlays(this)
        val battery = AirPodsMonitorService.latestBattery
        val activeChannel = FinderTonePlayer.activeChannel

        toggleButton.text = if (running) "停止监听" else "开始监听"
        overlayButton.text = if (overlayGranted) "悬浮窗权限：已开启" else "去开悬浮窗权限"

        // 仅在卡片内容或响铃状态变化时重建视图，防止 1 秒刷新把用户点击吃掉
        val cardKey = "${battery?.rawHex}|${battery?.leftPercent}|${battery?.rightPercent}|${battery?.isLidOpen}|$activeChannel"
        if (cardKey != lastCardKey) {
            lastCardKey = cardKey
            cardContainer.removeAllViews()
            cardContainer.addView(
                BatteryPopup.createCardView(
                    context = this,
                    battery = battery,
                    showDismissHint = false,
                    activeFinderChannel = activeChannel,
                    onLeftClick = { onEarbudClick(FinderTonePlayer.Channel.LEFT) },
                    onRightClick = { onEarbudClick(FinderTonePlayer.Channel.RIGHT) }
                )
            )
        }

        rawHexView.text = "原始报文（27 字节）：\n${battery?.rawHex ?: "--"}"
        renderDynamic()
    }

    private fun renderDynamic() {
        val running = AirPodsMonitorService.isRunning
        val overlayGranted = Settings.canDrawOverlays(this)
        val rssi = AirPodsMonitorService.latestRssi
        val updatedAt = AirPodsMonitorService.lastUpdatedAtMs

        val stateLine = if (running) "服务状态：${AirPodsMonitorService.statusMessage}" else "服务状态：未运行"
        val rssiText = rssi?.let { "${it} dBm" } ?: "--"
        val timeText = updatedAt?.let { timeFormat.format(Date(it)) } ?: "--"
        statusView.text = "$stateLine\n悬浮窗权限：${if (overlayGranted) "已允许" else "未允许"} · RSSI：$rssiText · 更新：$timeText"

        if (FinderTonePlayer.isPlaying) {
            val chLabel = FinderTonePlayer.activeChannel?.label ?: ""
            stopToneButton.text = "停止${chLabel}寻物音（剩余 ${FinderTonePlayer.remainingSeconds()} 秒）"
            stopToneButton.visibility = View.VISIBLE
        } else {
            stopToneButton.visibility = View.GONE
        }

        updateRadarDisplay(running, rssi, updatedAt)
    }

    private fun updateRadarDisplay(running: Boolean, rssi: Int?, updatedAt: Long?) {
        if (!running) {
            radarBar.progress = 0
            radarTextView.text = "请先点击「开始监听」启动近场扫描"
            return
        }
        if (rssi == null || updatedAt == null) {
            radarBar.progress = 0
            radarTextView.text = "等待 AirPods BLE 广播信号..."
            return
        }

        val ageMs = (System.currentTimeMillis() - updatedAt).coerceAtLeast(0L)
        val ageSec = ageMs / 1000L
        val normalized = (((rssi + 95).coerceIn(0, 60)) * 100) / 60

        val tier = when {
            rssi >= -52 -> "极近（< 0.5m）"
            rssi >= -68 -> "较近（~1m）"
            rssi >= -80 -> "较远（2~4m）"
            else -> "信号微弱"
        }

        val barColor = when {
            ageMs > RADAR_STALE_MS -> "#9AA0A6"
            rssi >= -52 -> "#81C995"
            rssi >= -68 -> "#8AB4F8"
            else -> "#FDD663"
        }
        radarBar.progressTintList = ColorStateList.valueOf(Color.parseColor(barColor))
        radarBar.progress = if (ageMs > RADAR_STALE_MS) 0 else normalized

        radarTextView.text = if (ageMs > RADAR_STALE_MS) {
            "信号中断（${ageSec} 秒前最后收到 ${rssi} dBm · 盒盖已关或距离过远）"
        } else {
            "${rssi} dBm · $tier · ${AirPodsMonitorService.rssiTrend} · ${ageSec} 秒前"
        }
    }

    private fun requiredPermissions(): List<String> = listOf(
        Manifest.permission.BLUETOOTH_SCAN,
        Manifest.permission.BLUETOOTH_CONNECT,
        Manifest.permission.ACCESS_FINE_LOCATION,
        Manifest.permission.ACCESS_COARSE_LOCATION
    )

    private fun hasRequiredPermissions(): Boolean =
        requiredPermissions().all { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

    private fun appVersionLabel(): String {
        val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            packageManager.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(0L))
        } else {
            @Suppress("DEPRECATION")
            packageManager.getPackageInfo(packageName, 0)
        }
        return "v${info.versionName ?: "?"}"
    }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()
}
