package tw.shield.home.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import kotlin.math.min

/**
 * Native Android TV-style minimalist network status vector icon:
 * - Wi-Fi with 0..4 signal strength bars (bottom dot + 3 concentric arcs)
 * - Ethernet LAN jack icon
 * - Disconnected Wi-Fi icon with diagonal slash
 */
class NetworkStatusIconView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    enum class NetworkType {
        WIFI,
        ETHERNET,
        OFFLINE
    }

    private var type: NetworkType = NetworkType.WIFI
    private var signalLevel: Int = 4 // 0..4

    private val activeColor = Color.parseColor("#D8DEE9")
    private val dimColor = Color.parseColor("#38FFFFFF")
    private val offlineColor = Color.parseColor("#66FFFFFF")

    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val arcRect = RectF()

    fun setNetworkState(type: NetworkType, signalLevel: Int = 4) {
        val clamped = signalLevel.coerceIn(0, 4)
        if (this.type != type || this.signalLevel != clamped) {
            this.type = type
            this.signalLevel = clamped
            invalidate()
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        val s = min(w, h)
        if (s <= 0f) return

        canvas.save()
        canvas.translate((w - s) / 2f, (h - s) / 2f)

        when (type) {
            NetworkType.WIFI -> drawWifi(canvas, s, signalLevel, offline = false)
            NetworkType.OFFLINE -> drawWifi(canvas, s, 0, offline = true)
            NetworkType.ETHERNET -> drawEthernet(canvas, s)
        }
        canvas.restore()
    }

    private fun drawWifi(canvas: Canvas, s: Float, level: Int, offline: Boolean) {
        val cx = s * 0.50f
        val cy = s * 0.80f
        val strokeW = (s * 0.095f).coerceAtLeast(1.8f)
        strokePaint.strokeWidth = strokeW

        // Level 1: bottom dot
        fillPaint.color = if (!offline && level >= 1) activeColor else dimColor
        canvas.drawCircle(cx, cy, strokeW * 0.65f, fillPaint)

        // Level 2, 3, 4: three concentric 90-degree arcs (-135° sweep +90°)
        val radii = floatArrayOf(s * 0.22f, s * 0.41f, s * 0.60f)
        for (i in radii.indices) {
            val requiredLevel = i + 2
            strokePaint.color = if (!offline && level >= requiredLevel) activeColor else dimColor
            val r = radii[i]
            arcRect.set(cx - r, cy - r, cx + r, cy + r)
            canvas.drawArc(arcRect, -135f, 90f, false, strokePaint)
        }

        if (offline) {
            strokePaint.color = offlineColor
            strokePaint.strokeWidth = (s * 0.085f).coerceAtLeast(1.6f)
            canvas.drawLine(s * 0.16f, s * 0.18f, s * 0.84f, s * 0.86f, strokePaint)
        }
    }

    private fun drawEthernet(canvas: Canvas, s: Float) {
        val strokeW = (s * 0.085f).coerceAtLeast(1.6f)
        strokePaint.strokeWidth = strokeW
        strokePaint.color = activeColor
        fillPaint.color = activeColor

        // Clean outer RJ45-style rounded frame
        arcRect.set(s * 0.14f, s * 0.18f, s * 0.86f, s * 0.82f)
        canvas.drawRoundRect(arcRect, s * 0.12f, s * 0.12f, strokePaint)

        // Top contact pins
        val pinTop = s * 0.28f
        val pinBot = s * 0.44f
        canvas.drawLine(s * 0.34f, pinTop, s * 0.34f, pinBot, strokePaint)
        canvas.drawLine(s * 0.50f, pinTop, s * 0.50f, pinBot, strokePaint)
        canvas.drawLine(s * 0.66f, pinTop, s * 0.66f, pinBot, strokePaint)

        // Bottom latch notch
        arcRect.set(s * 0.36f, s * 0.62f, s * 0.64f, s * 0.82f)
        canvas.drawRect(arcRect, fillPaint)
    }
}
