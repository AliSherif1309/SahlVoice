package com.sahl.voice

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.View
import android.view.animation.LinearInterpolator

internal class StageHaloView(context: Context) : View(context) {
    private var state: ImeDictationState = ImeDictationState.IDLE
    private var animProgress = 0f
    private var animator: ValueAnimator? = null
    private val rect = RectF()

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }
    private val accentPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val haloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }

    fun setState(newState: ImeDictationState) {
        if (state == newState) return
        state = newState
        stopAnim()
        when (newState) {
            ImeDictationState.PROCESSING -> {
                visibility = View.VISIBLE
                animator = ValueAnimator.ofFloat(0f, 360f).apply {
                    duration = 1100L
                    repeatCount = ValueAnimator.INFINITE
                    interpolator = LinearInterpolator()
                    addUpdateListener {
                        animProgress = it.animatedValue as Float
                        invalidate()
                    }
                    start()
                }
            }
            ImeDictationState.READY -> {
                visibility = View.VISIBLE
                animator = ValueAnimator.ofFloat(0.55f, 1.0f).apply {
                    duration = 950L
                    repeatMode = ValueAnimator.REVERSE
                    repeatCount = ValueAnimator.INFINITE
                    addUpdateListener {
                        animProgress = it.animatedValue as Float
                        invalidate()
                    }
                    start()
                }
            }
            ImeDictationState.IDLE, ImeDictationState.LISTENING -> {
                visibility = View.INVISIBLE
                animProgress = 0f
                invalidate()
            }
        }
    }

    private fun stopAnim() {
        animator?.cancel()
        animator = null
    }

    override fun onDetachedFromWindow() {
        stopAnim()
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val density = resources.displayMetrics.density
        val cx = w / 2f
        val cy = h / 2f
        val baseRadius = (minOf(w, h) / 2f) - (5f * density)

        when (state) {
            ImeDictationState.PROCESSING -> {
                val stroke = 3f * density
                trackPaint.strokeWidth = stroke
                trackPaint.color = 0x33E5BC54
                accentPaint.strokeWidth = stroke
                accentPaint.color = 0xFFE5BC54.toInt()
                rect.set(cx - baseRadius, cy - baseRadius, cx + baseRadius, cy + baseRadius)
                canvas.drawOval(rect, trackPaint)
                canvas.drawArc(rect, animProgress - 90f, 105f, false, accentPaint)
            }
            ImeDictationState.READY -> {
                val pulse = animProgress.coerceIn(0.55f, 1f)
                val outerRadius = baseRadius + 1.5f * density
                haloPaint.strokeWidth = 6f * density
                haloPaint.color = 0xFFE5BC54.toInt()
                haloPaint.alpha = (75 * pulse).toInt()
                canvas.drawCircle(cx, cy, outerRadius, haloPaint)

                accentPaint.strokeWidth = 2.5f * density
                accentPaint.color = SahlUi.EMERALD_BRIGHT
                accentPaint.alpha = (235 * pulse).toInt()
                canvas.drawCircle(cx, cy, baseRadius - 2.5f * density, accentPaint)
            }
            else -> Unit
        }
    }
}
