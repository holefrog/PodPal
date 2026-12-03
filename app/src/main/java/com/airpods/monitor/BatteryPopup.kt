package com.airpods.monitor

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView

/**
 * 底部悬浮电量弹窗（基于 TYPE_APPLICATION_OVERLAY，5 秒后自动收起，点击立即关闭）。
 */
object BatteryPopup {

    private const val TAG = "BatteryPopup"
    private const val AUTO_DISMISS_MS = 5_000L

    private val mainHandler = Handler(Looper.getMainLooper())
    private var currentView: View? = null
    private var currentWindowManager: WindowManager? = null
    private val dismissRunnable = Runnable { dismissOnMain() }

    fun show(context: Context, battery: AirPodsParser.AirPodsBattery) {
        if (!Settings.canDrawOverlays(context)) return

        val appContext = context.applicationContext
        mainHandler.post {
            dismissOnMain()

            val wm = appContext.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
                ?: return@post
            val card = buildCardView(appContext, battery)
            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                y = dp(appContext, 24)
            }

            try {
                wm.addView(card, params)
                currentView = card
                currentWindowManager = wm
                mainHandler.postDelayed(dismissRunnable, AUTO_DISMISS_MS)
            } catch (e: Exception) {
                Log.e(TAG, "显示悬浮窗失败: ${e.message}", e)
            }
        }
    }

    private fun dismissOnMain() {
        mainHandler.removeCallbacks(dismissRunnable)
        val view = currentView ?: return
        val wm = currentWindowManager
        currentView = null
        currentWindowManager = null

        try {
            wm?.removeViewImmediate(view)
        } catch (e: Exception) {
            Log.w(TAG, "移除悬浮窗异常: ${e.message}")
        }
    }

    private fun buildCardView(context: Context, battery: AirPodsParser.AirPodsBattery): View {
        val outer = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val side = dp(context, 16)
            setPadding(side, 0, side, 0)
        }

        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val pad = dp(context, 18)
            setPadding(pad, pad, pad, pad)
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#EB202124"))
                cornerRadius = dp(context, 20).toFloat()
            }
            setOnClickListener { dismissOnMain() }
        }

        val title = TextView(context).apply {
            text = battery.modelName
            textSize = 17f
            setTextColor(Color.WHITE)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
        }

        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            val top = dp(context, 14)
            setPadding(0, top, 0, dp(context, 10))
        }
        row.addView(buildColumn(context, "左耳", AirPodsParser.formatPercent(battery.leftPercent)))
        row.addView(buildColumn(context, "右耳", AirPodsParser.formatPercent(battery.rightPercent)))
        row.addView(buildColumn(context, "充电盒", AirPodsParser.formatPercent(battery.casePercent)))

        val hint = TextView(context).apply {
            text = "点击关闭 · 5 秒自动收起"
            textSize = 11f
            setTextColor(Color.parseColor("#9AA0A6"))
            gravity = Gravity.CENTER
        }

        card.addView(title)
        card.addView(row)
        card.addView(hint)
        outer.addView(card)
        return outer
    }

    private fun buildColumn(context: Context, label: String, value: String): View {
        return LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)

            addView(TextView(context).apply {
                text = value
                textSize = 22f
                setTextColor(Color.WHITE)
                typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
            })
            addView(TextView(context).apply {
                text = label
                textSize = 12f
                setTextColor(Color.parseColor("#BDC1C6"))
                gravity = Gravity.CENTER
            })
        }
    }

    private fun dp(context: Context, value: Int): Int =
        (value * context.resources.displayMetrics.density).toInt()
}
