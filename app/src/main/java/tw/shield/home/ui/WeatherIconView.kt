package tw.shield.home.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View
import tw.shield.home.weather.WeatherKind
import tw.shield.home.weather.WmoWeather
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * Crisp, resolution-independent vector weather icon inspired by Apple Weather / tvOS.
 * Renders glowing sun, crescent moon with stars, layered frosted clouds, raindrops, lightning, and snow.
 */
class WeatherIconView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private var kind: WeatherKind = WeatherKind.PARTLY_CLOUDY
    private var isDay: Boolean = true

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val eraserPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        xfermode = android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.CLEAR)
    }
    private val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val boltPath = Path()
    private val starPath = Path()
    private val rect = RectF()
    private val layerBounds = RectF()

    private var cachedBitmap: Bitmap? = null
    private var cacheDirty = true

    fun setWeather(weatherCode: Int, isDay: Boolean = true) {
        val newKind = WmoWeather.kindOf(weatherCode)
        if (this.kind != newKind || this.isDay != isDay) {
            this.kind = newKind
            this.isDay = isDay
            cacheDirty = true
            invalidate()
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w != oldw || h != oldh) {
            cacheDirty = true
        }
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        cachedBitmap?.recycle()
        cachedBitmap = null
        cacheDirty = true
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width
        val h = height
        if (w <= 0 || h <= 0) return

        var bmp = cachedBitmap
        if (cacheDirty || bmp == null || bmp.isRecycled || bmp.width != w || bmp.height != h) {
            bmp?.recycle()
            bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val c = Canvas(bmp)
            renderVector(c, w.toFloat(), h.toFloat())
            cachedBitmap = bmp
            cacheDirty = false
        }
        canvas.drawBitmap(bmp, 0f, 0f, bitmapPaint)
    }

    private fun renderVector(canvas: Canvas, w: Float, h: Float) {
        val s = min(w, h)
        if (s <= 0f) return

        val ox = (w - s) / 2f
        val oy = (h - s) / 2f
        canvas.save()
        canvas.translate(ox, oy)

        when (kind) {
            WeatherKind.CLEAR -> {
                if (isDay) drawSun(canvas, s * 0.50f, s * 0.50f, s * 0.24f, drawRays = true, scale = s)
                else drawMoon(canvas, s * 0.50f, s * 0.50f, s * 0.28f, s)
            }
            WeatherKind.PARTLY_CLOUDY -> {
                if (isDay) drawSun(canvas, s * 0.65f, s * 0.34f, s * 0.17f, drawRays = true, scale = s * 0.72f)
                else drawMoon(canvas, s * 0.66f, s * 0.32f, s * 0.19f, s * 0.75f)
                drawCloud(canvas, s * 0.44f, s * 0.62f, s * 0.68f, s * 0.34f, bright = true)
            }
            WeatherKind.CLOUDY -> {
                drawCloud(canvas, s * 0.58f, s * 0.44f, s * 0.56f, s * 0.27f, bright = false)
                drawCloud(canvas, s * 0.44f, s * 0.60f, s * 0.70f, s * 0.34f, bright = true)
            }
            WeatherKind.FOG -> {
                drawCloud(canvas, s * 0.50f, s * 0.44f, s * 0.68f, s * 0.32f, bright = true)
                drawFogLines(canvas, s)
            }
            WeatherKind.DRIZZLE -> {
                drawCloud(canvas, s * 0.50f, s * 0.42f, s * 0.68f, s * 0.33f, bright = true)
                drawRainDrops(canvas, s, count = 2, heavy = false)
            }
            WeatherKind.RAIN -> {
                drawCloud(canvas, s * 0.50f, s * 0.41f, s * 0.70f, s * 0.34f, bright = false)
                drawRainDrops(canvas, s, count = 3, heavy = false)
            }
            WeatherKind.HEAVY_RAIN -> {
                drawCloud(canvas, s * 0.50f, s * 0.40f, s * 0.72f, s * 0.34f, bright = false)
                drawRainDrops(canvas, s, count = 4, heavy = true)
            }
            WeatherKind.THUNDER -> {
                drawCloud(canvas, s * 0.50f, s * 0.38f, s * 0.72f, s * 0.34f, bright = false)
                drawLightning(canvas, s)
                drawRainDrops(canvas, s, count = 2, heavy = false, offsetRight = true)
            }
            WeatherKind.SNOW -> {
                drawCloud(canvas, s * 0.50f, s * 0.42f, s * 0.68f, s * 0.33f, bright = true)
                drawSnowflakes(canvas, s)
            }
        }
        canvas.restore()
    }

    private fun drawSun(canvas: Canvas, cx: Float, cy: Float, r: Float, drawRays: Boolean, scale: Float) {
        // Soft warm ambient halo
        fillPaint.shader = RadialGradient(
            cx, cy, r * 1.9f,
            intArrayOf(Color.argb(95, 255, 209, 102), Color.argb(0, 255, 180, 60)),
            floatArrayOf(0.25f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawCircle(cx, cy, r * 1.9f, fillPaint)

        // Rays
        if (drawRays) {
            strokePaint.shader = null
            strokePaint.color = Color.parseColor("#FFCA4B")
            strokePaint.strokeWidth = (scale * 0.055f).coerceAtLeast(1.8f)
            val inner = r * 1.32f
            val outer = r * 1.66f
            for (i in 0 until 8) {
                val rad = Math.toRadians(i * 45.0)
                val x1 = cx + (cos(rad) * inner).toFloat()
                val y1 = cy + (sin(rad) * inner).toFloat()
                val x2 = cx + (cos(rad) * outer).toFloat()
                val y2 = cy + (sin(rad) * outer).toFloat()
                canvas.drawLine(x1, y1, x2, y2, strokePaint)
            }
        }

        // Core sun sphere
        fillPaint.shader = LinearGradient(
            cx - r, cy - r, cx + r, cy + r,
            Color.parseColor("#FFE57F"),
            Color.parseColor("#FF9E2C"),
            Shader.TileMode.CLAMP
        )
        canvas.drawCircle(cx, cy, r, fillPaint)
        fillPaint.shader = null
    }

    private fun drawMoon(canvas: Canvas, cx: Float, cy: Float, r: Float, scale: Float) {
        // Soft cool-gold lunar glow
        fillPaint.shader = RadialGradient(
            cx, cy, r * 1.75f,
            intArrayOf(Color.argb(75, 255, 224, 130), Color.argb(0, 140, 175, 255)),
            floatArrayOf(0.2f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawCircle(cx, cy, r * 1.75f, fillPaint)
        fillPaint.shader = null

        // Crescent using saveLayer + CLEAR mask
        layerBounds.set(cx - r * 1.2f, cy - r * 1.2f, cx + r * 1.2f, cy + r * 1.2f)
        val saveCount = canvas.saveLayer(layerBounds, null)
        fillPaint.shader = LinearGradient(
            cx - r, cy - r, cx + r, cy + r,
            Color.parseColor("#FFF2B2"),
            Color.parseColor("#E8C46A"),
            Shader.TileMode.CLAMP
        )
        canvas.drawCircle(cx, cy, r, fillPaint)
        fillPaint.shader = null

        canvas.drawCircle(cx + r * 0.44f, cy - r * 0.24f, r * 0.84f, eraserPaint)
        canvas.restoreToCount(saveCount)

        // Two delicate stars
        fillPaint.color = Color.parseColor("#DCE8FF")
        drawStar(canvas, cx + r * 0.72f, cy - r * 0.62f, scale * 0.055f)
        drawStar(canvas, cx + r * 0.96f, cy + r * 0.08f, scale * 0.038f)
    }

    private fun drawStar(canvas: Canvas, cx: Float, cy: Float, r: Float) {
        starPath.reset()
        starPath.moveTo(cx, cy - r)
        starPath.quadTo(cx, cy, cx + r, cy)
        starPath.quadTo(cx, cy, cx, cy + r)
        starPath.quadTo(cx, cy, cx - r, cy)
        starPath.quadTo(cx, cy, cx, cy - r)
        starPath.close()
        canvas.drawPath(starPath, fillPaint)
    }

    private fun drawCloud(canvas: Canvas, cx: Float, cy: Float, w: Float, h: Float, bright: Boolean) {
        val left = cx - w / 2f
        val top = cy - h / 2f
        val bottom = cy + h / 2f

        fillPaint.shader = LinearGradient(
            cx, top - h * 0.35f, cx, bottom,
            if (bright) Color.parseColor("#F5F8FC") else Color.parseColor("#B6C4D6"),
            if (bright) Color.parseColor("#BCC9DB") else Color.parseColor("#7E8FA6"),
            Shader.TileMode.CLAMP
        )

        // Base rounded pill
        val baseH = h * 0.62f
        rect.set(left, bottom - baseH, left + w, bottom)
        canvas.drawRoundRect(rect, baseH / 2f, baseH / 2f, fillPaint)

        // Left puff
        canvas.drawCircle(left + w * 0.32f, bottom - baseH * 0.85f, h * 0.44f, fillPaint)
        // Main upper puff
        canvas.drawCircle(left + w * 0.56f, bottom - baseH * 1.05f, h * 0.56f, fillPaint)
        // Right puff
        canvas.drawCircle(left + w * 0.76f, bottom - baseH * 0.66f, h * 0.36f, fillPaint)

        fillPaint.shader = null
    }

    private fun drawRainDrops(canvas: Canvas, s: Float, count: Int, heavy: Boolean, offsetRight: Boolean = false) {
        strokePaint.shader = LinearGradient(
            0f, s * 0.62f, 0f, s * 0.90f,
            Color.parseColor("#7CC4FA"),
            Color.parseColor("#4A90E2"),
            Shader.TileMode.CLAMP
        )
        strokePaint.strokeWidth = (s * (if (heavy) 0.062f else 0.056f)).coerceAtLeast(1.8f)

        val startX = if (offsetRight) s * 0.56f else s * (0.50f - (count - 1) * 0.095f)
        val step = s * 0.19f
        val len = s * (if (heavy) 0.21f else 0.15f)
        for (i in 0 until count) {
            val x = startX + i * step
            val y = s * (if (i % 2 == 0) 0.66f else 0.70f)
            canvas.drawLine(x, y, x - len * 0.32f, y + len, strokePaint)
        }
        strokePaint.shader = null
    }

    private fun drawLightning(canvas: Canvas, s: Float) {
        fillPaint.shader = LinearGradient(
            s * 0.40f, s * 0.55f, s * 0.44f, s * 0.92f,
            Color.parseColor("#FFE57F"),
            Color.parseColor("#FFA726"),
            Shader.TileMode.CLAMP
        )
        boltPath.reset()
        boltPath.moveTo(s * 0.47f, s * 0.56f)
        boltPath.lineTo(s * 0.35f, s * 0.74f)
        boltPath.lineTo(s * 0.44f, s * 0.74f)
        boltPath.lineTo(s * 0.38f, s * 0.92f)
        boltPath.lineTo(s * 0.55f, s * 0.69f)
        boltPath.lineTo(s * 0.46f, s * 0.69f)
        boltPath.close()
        canvas.drawPath(boltPath, fillPaint)
        fillPaint.shader = null
    }

    private fun drawFogLines(canvas: Canvas, s: Float) {
        strokePaint.shader = null
        strokePaint.strokeWidth = (s * 0.055f).coerceAtLeast(1.8f)
        strokePaint.color = Color.argb(170, 200, 212, 226)
        canvas.drawLine(s * 0.20f, s * 0.70f, s * 0.80f, s * 0.70f, strokePaint)
        strokePaint.color = Color.argb(120, 200, 212, 226)
        canvas.drawLine(s * 0.28f, s * 0.82f, s * 0.72f, s * 0.82f, strokePaint)
    }

    private fun drawSnowflakes(canvas: Canvas, s: Float) {
        fillPaint.shader = null
        fillPaint.color = Color.parseColor("#E3F4FF")
        val r = (s * 0.045f).coerceAtLeast(1.6f)
        canvas.drawCircle(s * 0.32f, s * 0.72f, r, fillPaint)
        canvas.drawCircle(s * 0.50f, s * 0.78f, r * 1.05f, fillPaint)
        canvas.drawCircle(s * 0.68f, s * 0.72f, r, fillPaint)
        canvas.drawCircle(s * 0.41f, s * 0.86f, r * 0.85f, fillPaint)
        canvas.drawCircle(s * 0.59f, s * 0.86f, r * 0.85f, fillPaint)
    }
}
