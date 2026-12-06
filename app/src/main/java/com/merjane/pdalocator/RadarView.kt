package com.merjane.pdalocator

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.util.AttributeSet
import android.view.View
import android.view.animation.LinearInterpolator
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

class RadarView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    companion object {
        private const val MIN_RSSI = -100f
        private const val MAX_RSSI = -30f
        private const val RING_COUNT = 3
        private const val SWEEP_DURATION_MS = 3000L
        private const val SWEEP_TRAIL_DEGREES = 28f
        private const val SMOOTHING_DURATION_MS = 400L
        private const val MIN_TARGET_RADIUS = 24f
    }

    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3f
        color = Color.parseColor("#2E7D32")
        alpha = 90
    }

    private val backgroundPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.parseColor("#0A0A0A")
    }

    private val sweepPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.parseColor("#4CAF50")
        alpha = 70
    }

    private val blipPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 5f
        color = Color.parseColor("#9E9E9E")
    }

    private val targetFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        alpha = 50
    }

    private val centerDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.parseColor("#4CAF50")
    }

    // Sweep animation
    private var sweepAngle = 0f
    private var sweepAnimator: ValueAnimator? = null

    // Target state
    private var hasTarget = false
    private var targetFraction = 1f   // raw target: 1 = far, 0 = very close
    private var shownFraction = 1f    // smoothed value actually drawn
    private var targetColor = Color.parseColor("#2196F3")
    private var fractionAnimator: ValueAnimator? = null

    // stableSeed kept so existing callers don't break; no longer used
    @Suppress("UNUSED_PARAMETER")
    fun updateTarget(rssi: Int, stableSeed: String = "", color: Int) {
        val clamped = rssi.toFloat().coerceIn(MIN_RSSI, MAX_RSSI)
        val closeness = (clamped - MIN_RSSI) / (MAX_RSSI - MIN_RSSI)
        targetFraction = 1f - closeness
        targetColor = color

        if (!hasTarget) {
            shownFraction = targetFraction
            hasTarget = true
            invalidate()
            return
        }

        fractionAnimator?.cancel()
        fractionAnimator = ValueAnimator.ofFloat(shownFraction, targetFraction).apply {
            duration = SMOOTHING_DURATION_MS
            addUpdateListener {
                shownFraction = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    fun clearTarget() {
        fractionAnimator?.cancel()
        hasTarget = false
        invalidate()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        sweepAnimator = ValueAnimator.ofFloat(0f, 360f).apply {
            duration = SWEEP_DURATION_MS
            repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
            addUpdateListener {
                sweepAngle = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        sweepAnimator?.cancel()
        sweepAnimator = null
        fractionAnimator?.cancel()
        fractionAnimator = null
    }

    @SuppressLint("DrawAllocation")
    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)

        val cx = width / 2f
        val cy = height / 2f
        val maxRadius = min(width, height) / 2f - 16f
        if (maxRadius <= 0f) return

        // Background
        canvas.drawCircle(cx, cy, maxRadius, backgroundPaint)

        // Distance rings
        for (i in 1..RING_COUNT) {
            val r = maxRadius * (i / RING_COUNT.toFloat())
            canvas.drawCircle(cx, cy, r, ringPaint)
        }

        // Sweep
        val sweepRad = Math.toRadians(sweepAngle.toDouble())
        val trailRad = Math.toRadians((sweepAngle - SWEEP_TRAIL_DEGREES).toDouble())
        val sweepPath = Path().apply {
            moveTo(cx, cy)
            lineTo(cx + maxRadius * cos(sweepRad).toFloat(), cy + maxRadius * sin(sweepRad).toFloat())
            lineTo(cx + maxRadius * cos(trailRad).toFloat(), cy + maxRadius * sin(trailRad).toFloat())
            close()
        }
        canvas.drawPath(sweepPath, sweepPaint)

        // Target ring: shrinks toward the center as the device gets closer
        if (hasTarget) {
            val ringRadius = MIN_TARGET_RADIUS + (maxRadius - MIN_TARGET_RADIUS) * shownFraction

            targetFillPaint.color = targetColor
            targetFillPaint.alpha = 50
            canvas.drawCircle(cx, cy, ringRadius, targetFillPaint)

            blipPaint.color = targetColor
            canvas.drawCircle(cx, cy, ringRadius, blipPaint)
        }

        // Center dot (drawn last so it stays on top)
        canvas.drawCircle(cx, cy, 10f, centerDotPaint)
    }
}