package com.airpods.monitor

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

/**
 * 主界面双耳 + 充电盒（开/关）矢量图标电量卡片。
 */
object BatteryCardView {

    fun create(
        context: Context,
        battery: AirPodsParser.AirPodsBattery?,
        isLidOpenNow: Boolean,
        activeFinderChannel: FinderTonePlayer.Channel?,
        onLeftClick: () -> Unit,
        onRightClick: () -> Unit
    ): View {
        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val pad = dp(context, 18)
            setPadding(pad, pad, pad, pad)
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#EB202124"))
                cornerRadius = dp(context, 20).toFloat()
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

        val caseIcon = if (isLidOpenNow) R.drawable.ic_case_open else R.drawable.ic_case_closed
        val caseLabel = when {
            battery == null -> "充电盒"
            isLidOpenNow -> "充电盒（开）"
            else -> "充电盒（合）"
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
        card.addView(TextView(context).apply {
            text = "点击左 / 右耳图标播放 10 秒寻物音（放回盒内或再点停止）"
            textSize = 11f
            setTextColor(Color.parseColor("#9AA0A6"))
            gravity = Gravity.CENTER
        })

        return card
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
