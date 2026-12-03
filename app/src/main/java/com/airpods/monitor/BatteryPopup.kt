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
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

/**
 * 底部悬浮电量弹窗（基于 TYPE_APPLICATION_OVERLAY，5 秒后自动收起，点击立即关闭），
 * 并提供与主界面共用的双耳 + 充电盒（开/关）矢量图标电量卡片。
 */
object BatteryPopup {

    private const val TAG = "BatteryPopup"
    private const val AUTO_DISMISS_MS = 5_000L

    private val mainHandler = Handler(Looper.getMainLooper())
    private var currentView: View? = null
    private var currentWindowManager: WindowManager? = null
    private val dismissRunnable = Runnable { dismissOnMain() }

    fun show(
        context: Context,
        battery: AirPodsParser.AirPodsBattery,
        onError: ((String) -> Unit)? = null
    ) {
        if (!Settings.canDrawOverlays(context)) {
            onError?.invoke("无悬浮窗权限")
            return
        }

        val appContext = context.applicationContext
        mainHandler.post {
            dismissOnMain()

            val wm = appContext.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
            if (wm == null) {
                onError?.invoke("无法获取 WindowManager")
                return@post
            }

            val outer = LinearLayout(appContext).apply {
                orientation = LinearLayout.VERTICAL
                val side = dp(appContext, 16)
                setPadding(side, 0, side, 0)
                addView(
                    createCardView(
                        context = appContext,
                        battery = battery,
                        showDismissHint = true,
                        onCardClick = { dismissOnMain() }
                    )
                )
            }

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
                wm.addView(outer, params)
                currentView = outer
                currentWindowManager = wm
                mainHandler.postDelayed(dismissRunnable, AUTO_DISMISS_MS)
            } catch (e: Exception) {
                val msg = e.message ?: e.javaClass.simpleName
                Log.e(TAG, "显示悬浮窗失败: $msg", e)
                onError?.invoke("弹窗异常: $msg")
            }
        }
    }

    fun createCardView(
        context: Context,
        battery: AirPodsParser.AirPodsBattery?,
        showDismissHint: Boolean,
        activeFinderChannel: FinderTonePlayer.Channel? = null,
        onLeftClick: (() -> Unit)? = null,
        onRightClick: (() -> Unit)? = null,
        onCardClick: (() -> Unit)? = null
    ): View {
        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val pad = dp(context, 18)
            setPadding(pad, pad, pad, pad)
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#EB202124"))
                cornerRadius = dp(context, 20).toFloat()
            }
            if (onCardClick != null) {
                setOnClickListener { onCardClick() }
            }
        }

        val title = TextView(context).apply {
            text = battery?.modelName ?: "AirPods 2（等待广播）"
            textSize = 17f
            setTextColor(Color.WHITE)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
        }

        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, dp(context, 12), 0, dp(context, 8))
        }

        val caseIcon = if (battery?.isLidOpen == true) R.drawable.ic_case_open else R.drawable.ic_case_closed
        val caseLabel = when (battery?.isLidOpen) {
            true -> "充电盒（开）"
            false -> "充电盒（合）"
            null -> "充电盒"
        }

        val leftLabel = if (activeFinderChannel == FinderTonePlayer.Channel.LEFT) "左耳 · 响铃中" else "左耳"
        val rightLabel = if (activeFinderChannel == FinderTonePlayer.Channel.RIGHT) "右耳 · 响铃中" else "右耳"

        row.addView(
            buildColumn(
                context = context,
                iconRes = R.drawable.ic_pod_left,
                label = leftLabel,
                value = AirPodsParser.formatPercent(battery?.leftPercent),
                highlighted = activeFinderChannel == FinderTonePlayer.Channel.LEFT,
                onClick = onLeftClick
            )
        )
        row.addView(
            buildColumn(
                context = context,
                iconRes = R.drawable.ic_pod_right,
                label = rightLabel,
                value = AirPodsParser.formatPercent(battery?.rightPercent),
                highlighted = activeFinderChannel == FinderTonePlayer.Channel.RIGHT,
                onClick = onRightClick
            )
        )
        row.addView(
            buildColumn(
                context = context,
                iconRes = caseIcon,
                label = caseLabel,
                value = AirPodsParser.formatPercent(battery?.casePercent),
                highlighted = false,
                onClick = null
            )
        )

        card.addView(title)
        card.addView(row)

        val footerText = when {
            showDismissHint -> "点击关闭 · 5 秒自动收起"
            onLeftClick != null || onRightClick != null -> "点击左 / 右耳图标播放 10 秒寻物音（轻点两下耳机或再点图标静音）"
            else -> null
        }
        if (footerText != null) {
            card.addView(TextView(context).apply {
                text = footerText
                textSize = 11f
                setTextColor(Color.parseColor("#9AA0A6"))
                gravity = Gravity.CENTER
            })
        }

        return card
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

    private fun buildColumn(
        context: Context,
        iconRes: Int,
        label: String,
        value: String,
        highlighted: Boolean,
        onClick: (() -> Unit)?
    ): View {
        return LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            val vPad = dp(context, 8)
            val hPad = dp(context, 4)
            setPadding(hPad, vPad, hPad, vPad)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)

            if (highlighted) {
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#551A73E8"))
                    cornerRadius = dp(context, 12).toFloat()
                }
            }
            if (onClick != null) {
                isClickable = true
                setOnClickListener { onClick() }
            }

            addView(ImageView(context).apply {
                setImageResource(iconRes)
                val size = dp(context, 38)
                layoutParams = LinearLayout.LayoutParams(size, size).apply {
                    bottomMargin = dp(context, 6)
                }
            })
            addView(TextView(context).apply {
                text = value
                textSize = 21f
                setTextColor(Color.WHITE)
                typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
            })
            addView(TextView(context).apply {
                text = label
                textSize = 12f
                setTextColor(Color.parseColor(if (highlighted) "#8AB4F8" else "#BDC1C6"))
                gravity = Gravity.CENTER
            })
        }
    }

    private fun dp(context: Context, value: Int): Int =
        (value * context.resources.displayMetrics.density).toInt()
}
