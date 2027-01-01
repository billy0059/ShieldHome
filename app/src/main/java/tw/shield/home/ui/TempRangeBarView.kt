package tw.shield.home.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View

/**
 * Apple Weather-style horizontal temperature range capsule bar, caching its LinearGradient
 * so repeated onDraw passes allocate zero objects.
 */
class TempRangeBarView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private var weekMin: Double = 10.0
    private var weekMax: Double = 30.0
    private var dayMin: Double = 15.0
    private var dayMax: Double = 24.0
    private var shaderDirty: Boolean = true

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.parseColor("#24FFFFFF")
    }
    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val trackRect = RectF()
    private val barRect = RectF()

    fun setRange(weekMin: Double, weekMax: Double, dayMin: Double, dayMax: Double) {
        if (this.weekMin == weekMin && this.weekMax == weekMax &&
            this.dayMin == dayMin && this.dayMax == dayMax
        ) return
        this.weekMin = weekMin
        this.weekMax = weekMax
        this.dayMin = dayMin
        this.dayMax = dayMax
        shaderDirty = true
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        shaderDirty = true
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val radius = h / 2f
        if (shaderDirty) {
            trackRect.set(0f, 0f, w, h)
            val span = (weekMax - weekMin).coerceAtLeast(1.0)
            val startFrac = ((dayMin - weekMin) / span).toFloat().coerceIn(0f, 1f)
            val endFrac = ((dayMax - weekMin) / span).toFloat().coerceIn(startFrac, 1f)
            val left = startFrac * w
            val right = (endFrac * w).coerceAtLeast(left + h).coerceAtMost(w)
            barRect.set(left, 0f, right, h)
            barPaint.shader = LinearGradient(
                left, 0f, right, 0f,
                colorForTemp(dayMin),
                colorForTemp(dayMax),
                Shader.TileMode.CLAMP
            )
            shaderDirty = false
        }

        canvas.drawRoundRect(trackRect, radius, radius, trackPaint)
        canvas.drawRoundRect(barRect, radius, radius, barPaint)
    }

    private fun colorForTemp(tempC: Double): Int = when {
        tempC <= 12.0 -> Color.parseColor("#56CCF2") // Crisp cool cyan
        tempC <= 18.0 -> Color.parseColor("#6BA3D6") // Slate sky blue
        tempC <= 24.0 -> Color.parseColor("#78C29E") // Soft temperate mint
        tempC <= 29.0 -> Color.parseColor("#F2C94C") // Warm sun gold
        else -> Color.parseColor("#F28B50")          // Warm coral
    }
}
