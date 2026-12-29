package com.duster.dash.ui

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.*
import android.util.AttributeSet
import android.util.TypedValue
import android.view.View
import android.view.animation.DecelerateInterpolator
import androidx.annotation.AttrRes
import com.duster.dash.R
import java.util.Locale
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

class DialView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private var dialTitle: String = "Speed"
    private var dialUnit: String = "km/h"
    private var minValue: Float = 0f
    private var maxValue: Float = 200f
    private var warningStart: Float = 160f
    private var showDecimal: Boolean = false

    private var currentValue: Float = 0f
    private var animator: ValueAnimator? = null

    private val startAngle = 135f
    private val sweepAngle = 270f

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.BUTT
    }
    private val activePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.BUTT
    }
    private val warningPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.BUTT
    }
    private val tickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val needlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val valueTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }
    private val unitTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
    }
    private val titleTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }
    private val boundTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
    }

    private val arcRect = RectF()

    init {
        attrs?.let {
            val ta = context.obtainStyledAttributes(it, R.styleable.DialView)
            dialTitle = ta.getString(R.styleable.DialView_dialTitle) ?: dialTitle
            dialUnit = ta.getString(R.styleable.DialView_dialUnit) ?: dialUnit
            minValue = ta.getFloat(R.styleable.DialView_minValue, minValue)
            maxValue = ta.getFloat(R.styleable.DialView_maxValue, maxValue)
            warningStart = ta.getFloat(R.styleable.DialView_warningStart, warningStart)
            showDecimal = ta.getBoolean(R.styleable.DialView_showDecimal, showDecimal)
            ta.recycle()
        }
        currentValue = minValue
        refreshThemeColors()
    }

    fun refreshThemeColors() {
        val textPrimary = resolveColor(R.attr.dashTextPrimary)
        val textSecondary = resolveColor(R.attr.dashTextSecondary)
        val accent = resolveColor(R.attr.dashAccent)
        val track = resolveColor(R.attr.dashDialTrack)
        val warning = resolveColor(R.attr.dashWarningZone)

        trackPaint.color = track
        activePaint.color = accent
        warningPaint.color = warning
        tickPaint.color = textSecondary
        needlePaint.color = textPrimary
        valueTextPaint.color = textPrimary
        unitTextPaint.color = textSecondary
        titleTextPaint.color = textPrimary
        boundTextPaint.color = textSecondary
        invalidate()
    }

    private fun resolveColor(@AttrRes attr: Int): Int {
        val tv = TypedValue()
        context.theme.resolveAttribute(attr, tv, true)
        return tv.data
    }

    fun setValue(newValue: Float) {
        val clamped = newValue.coerceIn(minValue, maxValue)
        animator?.cancel()
        animator = ValueAnimator.ofFloat(currentValue, clamped).apply {
            duration = 140L
            interpolator = DecelerateInterpolator()
            addUpdateListener {
                currentValue = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val size = min(width, height).toFloat()
        if (size <= 0f) return

        val cx = width / 2f
        val cy = height / 2f
        val strokeW = size * 0.065f
        val radius = (size / 2f) - strokeW

        trackPaint.strokeWidth = strokeW
        activePaint.strokeWidth = strokeW
        warningPaint.strokeWidth = strokeW
        tickPaint.strokeWidth = size * 0.012f
        needlePaint.strokeWidth = size * 0.022f

        arcRect.set(cx - radius, cy - radius, cx + radius, cy + radius)

        // 1. Background Track Arc
        canvas.drawArc(arcRect, startAngle, sweepAngle, false, trackPaint)

        // 2. Warning Zone Arc
        val warnFraction = ((warningStart - minValue) / (maxValue - minValue)).coerceIn(0f, 1f)
        val warnStartAngle = startAngle + (sweepAngle * warnFraction)
        val warnSweep = sweepAngle * (1f - warnFraction)
        if (warnSweep > 0f) {
            canvas.drawArc(arcRect, warnStartAngle, warnSweep, false, warningPaint)
        }

        // 3. Active Value Arc
        val valFraction = ((currentValue - minValue) / (maxValue - minValue)).coerceIn(0f, 1f)
        val activeSweep = sweepAngle * valFraction
        if (activeSweep > 0f) {
            canvas.drawArc(arcRect, startAngle, activeSweep, false, activePaint)
        }

        // 4. Tick Marks (11 ticks)
        val tickOuter = radius - strokeW * 0.85f
        val tickInner = tickOuter - (size * 0.045f)
        for (i in 0..10) {
            val angleDeg = startAngle + (sweepAngle * (i / 10f))
            val rad = Math.toRadians(angleDeg.toDouble())
            val x1 = cx + (tickInner * cos(rad)).toFloat()
            val y1 = cy + (tickInner * sin(rad)).toFloat()
            val x2 = cx + (tickOuter * cos(rad)).toFloat()
            val y2 = cy + (tickOuter * sin(rad)).toFloat()
            canvas.drawLine(x1, y1, x2, y2, tickPaint)
        }

        // 5. Needle Pointer
        val needleAngle = startAngle + activeSweep
        val needleRad = Math.toRadians(needleAngle.toDouble())
        val nStart = radius * 0.56f
        val nEnd = radius - strokeW * 0.35f
        canvas.drawLine(
            cx + (nStart * cos(needleRad)).toFloat(),
            cy + (nStart * sin(needleRad)).toFloat(),
            cx + (nEnd * cos(needleRad)).toFloat(),
            cy + (nEnd * sin(needleRad)).toFloat(),
            needlePaint
        )

        // 6. Center Value, Unit, Title & Min/Max Labels
        valueTextPaint.textSize = size * 0.21f
        unitTextPaint.textSize = size * 0.075f
        titleTextPaint.textSize = size * 0.095f
        boundTextPaint.textSize = size * 0.068f

        val formattedValue = if (showDecimal) {
            String.format(Locale.US, "%.1f", currentValue)
        } else {
            currentValue.toInt().toString()
        }

        canvas.drawText(formattedValue, cx, cy + (size * 0.04f), valueTextPaint)
        canvas.drawText(dialUnit, cx, cy + (size * 0.14f), unitTextPaint)
        canvas.drawText(dialTitle, cx, cy + (radius * 0.82f), titleTextPaint)

        val minLabel = minValue.toInt().toString()
        val maxLabel = maxValue.toInt().toString()
        canvas.drawText(minLabel, cx - (radius * 0.62f), cy + (radius * 0.88f), boundTextPaint)
        canvas.drawText(maxLabel, cx + (radius * 0.62f), cy + (radius * 0.88f), boundTextPaint)
    }
}
