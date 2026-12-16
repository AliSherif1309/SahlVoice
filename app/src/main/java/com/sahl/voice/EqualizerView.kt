package com.sahl.voice

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.View
import kotlin.math.abs

class EqualizerView(context: Context) : View(context) {
    private val barCount = 9
    private val weights = floatArrayOf(0.42f, 0.65f, 0.82f, 0.95f, 1.0f, 0.95f, 0.82f, 0.65f, 0.42f)
    private val heights = FloatArray(barCount) { 0.16f }
    private var targetLevel = 0
    private var active = false
    private var phase = 0f

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    fun setActive(isActive: Boolean) {
        if (active == isActive) return
        active = isActive
        if (!isActive) {
            targetLevel = 0
            for (i in 0 until barCount) heights[i] = 0.16f
        }
        invalidate()
    }

    fun setLevel(level: Int) {
        targetLevel = level.coerceIn(0, 100)
        phase += 0.55f
        val norm = targetLevel / 100f
        for (i in 0 until barCount) {
            val ripple = 0.78f + 0.22f * kotlin.math.sin(phase + i * 0.85f)
            val target = if (active) (0.18f + norm * weights[i] * ripple).coerceIn(0.16f, 1.0f) else 0.16f
            heights[i] = heights[i] * 0.45f + target * 0.55f
        }
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val density = resources.displayMetrics.density
        val barWidth = (4f * density).coerceAtMost(w / (barCount * 2f))
        val gap = (5f * density).coerceAtMost((w - barWidth * barCount) / (barCount - 1).coerceAtLeast(1))
        val totalWidth = barCount * barWidth + (barCount - 1) * gap
        val startX = (w - totalWidth) / 2f
        val centerY = h / 2f
        val radius = barWidth / 2f
        val maxHalfH = (h * 0.46f).coerceAtLeast(barWidth)

        for (i in 0 until barCount) {
            val halfH = (maxHalfH * heights[i]).coerceAtLeast(barWidth * 0.6f)
            val x = startX + i * (barWidth + gap)
            val isCenter = i == barCount / 2
            paint.color = when {
                !active -> SahlUi.mutedInk(context)
                isCenter -> SahlUi.GOLD
                abs(i - barCount / 2) <= 1 -> SahlUi.EMERALD_BRIGHT
                else -> SahlUi.EMERALD
            }
            paint.alpha = if (active) 255 else 90
            canvas.drawRoundRect(
                x,
                centerY - halfH,
                x + barWidth,
                centerY + halfH,
                radius,
                radius,
                paint
            )
        }
    }
}
