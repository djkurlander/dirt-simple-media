package com.kurlander.dirtsimplemedia.benchmark

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import com.kurlander.dirtsimplemedia.R

/**
 * Compact, non-interactive caregiver battery pill showing a live charge-level bar + percentage.
 * Shown on Home and media-browse screens (never during fullscreen video/photo viewing),
 * so battery status stays visible even with Android's system status bar disabled in Lock Task.
 */
class BatteryBadgeView(context: Context) : LinearLayout(context) {
    private val iconView = BatteryIconView(context)
    private val percentText = TextView(context).apply {
        textSize = 15f
        setTextColor(Color.WHITE)
        setPadding(dp(7), 0, 0, 0)
    }

    private var receiverRegistered = false
    private val batteryReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            update(DeviceConditionsProbe.readBattery(context, intent))
        }
    }

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(10), dp(6), dp(12), dp(6))
        isClickable = false
        isFocusable = false
        addView(iconView, LayoutParams(dp(26), dp(15)))
        addView(percentText, LayoutParams(-2, -2))
        update(DeviceConditionsProbe.readBattery(context))
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (!receiverRegistered) {
            val filter = IntentFilter(Intent.ACTION_BATTERY_CHANGED)
            if (Build.VERSION.SDK_INT >= 33) {
                context.registerReceiver(batteryReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                @Suppress("UnspecifiedRegisterReceiverFlag")
                context.registerReceiver(batteryReceiver, filter)
            }
            receiverRegistered = true
        }
        update(DeviceConditionsProbe.readBattery(context))
    }

    override fun onDetachedFromWindow() {
        if (receiverRegistered) {
            try {
                context.unregisterReceiver(batteryReceiver)
            } catch (_: Exception) {
            }
            receiverRegistered = false
        }
        super.onDetachedFromWindow()
    }

    fun update(telemetry: BatteryTelemetry) {
        val pct = telemetry.percent.coerceIn(0, 100)
        percentText.text = if (telemetry.isCharging) {
            context.getString(R.string.battery_badge_charging_label, pct)
        } else {
            context.getString(R.string.battery_badge_label, pct)
        }
        contentDescription = if (telemetry.isCharging) {
            context.getString(R.string.battery_badge_charging_desc, pct)
        } else {
            context.getString(R.string.battery_badge_desc, pct)
        }

        val (pillBg, fillColor) = when {
            telemetry.isCharging -> Color.argb(195, 28, 88, 54) to Color.rgb(126, 232, 162)
            pct <= 15 -> Color.argb(215, 152, 34, 44) to Color.rgb(255, 118, 128)
            pct <= 25 -> Color.argb(210, 146, 94, 20) to Color.rgb(255, 210, 102)
            else -> Color.argb(185, 30, 48, 72) to Color.rgb(218, 232, 248)
        }
        background = GradientDrawable().apply {
            setColor(pillBg)
            cornerRadius = dp(14).toFloat()
            setStroke(dp(1), Color.argb(70, 255, 255, 255))
        }
        iconView.setBattery(pct, fillColor)
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    private class BatteryIconView(context: Context) : View(context) {
        private var percent: Int = 100
        private var fillColor: Int = Color.WHITE
        private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.STROKE
        }
        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }
        private val capPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.FILL
        }
        private val bodyRect = RectF()
        private val fillRect = RectF()
        private val capRect = RectF()

        fun setBattery(pct: Int, color: Int) {
            percent = pct.coerceIn(0, 100)
            fillColor = color
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return
            val stroke = (h * 0.12f).coerceAtLeast(1.5f)
            strokePaint.strokeWidth = stroke

            val capW = (w * 0.11f).coerceAtLeast(2f)
            val capH = h * 0.44f
            val bodyRight = w - capW - stroke

            bodyRect.set(stroke / 2f, stroke / 2f, bodyRight, h - stroke / 2f)
            val r = h * 0.18f
            canvas.drawRoundRect(bodyRect, r, r, strokePaint)

            capRect.set(bodyRight + stroke * 0.5f, (h - capH) / 2f, w, (h + capH) / 2f)
            canvas.drawRoundRect(capRect, capW * 0.4f, capW * 0.4f, capPaint)

            val pad = stroke * 1.35f
            val innerMaxW = (bodyRight - pad) - pad
            if (innerMaxW > 0f && percent > 0) {
                val fillW = (innerMaxW * (percent / 100f)).coerceAtLeast(stroke)
                fillPaint.color = fillColor
                fillRect.set(pad, pad, pad + fillW, h - pad)
                canvas.drawRoundRect(fillRect, r * 0.5f, r * 0.5f, fillPaint)
            }
        }
    }
}
