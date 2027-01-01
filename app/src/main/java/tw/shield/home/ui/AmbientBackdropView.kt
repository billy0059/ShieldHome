package tw.shield.home.ui

import android.animation.ArgbEvaluator
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LightingColorFilter
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View
import android.view.animation.DecelerateInterpolator

/**
 * CleanYourTV-style pitch-black background with a restrained ambient radial glow.
 * Pre-renders the radial falloff ONCE into a tiny 64x36 mask bitmap and tints it via
 * LightingColorFilter during animations — zero per-frame Shader allocations on 4K TVs.
 */
class AmbientBackdropView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    companion object {
        private const val MASK_W = 64
        private const val MASK_H = 36

        // Shared tiny (~9 KB) white-to-transparent radial falloff texture stretched smoothly by GPU
        private val glowMaskBitmap: Bitmap by lazy {
            val bmp = Bitmap.createBitmap(MASK_W, MASK_H, Bitmap.Config.ARGB_8888)
            val c = Canvas(bmp)
            val p = Paint(Paint.ANTI_ALIAS_FLAG)
            p.shader = RadialGradient(
                MASK_W * 0.5f,
                MASK_H * 0.88f,
                MASK_W * 0.65f,
                intArrayOf(
                    Color.argb(100, 255, 255, 255),
                    Color.argb(38, 255, 255, 255),
                    Color.TRANSPARENT
                ),
                floatArrayOf(0f, 0.45f, 1f),
                Shader.TileMode.CLAMP
            )
            c.drawRect(0f, 0f, MASK_W.toFloat(), MASK_H.toFloat(), p)
            bmp
        }
    }

    private val neutralTint = Color.rgb(22, 24, 28)
    private var currentTint = neutralTint
    private var animator: ValueAnimator? = null
    private val evaluator = ArgbEvaluator()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val destRect = RectF()

    init {
        paint.colorFilter = LightingColorFilter(currentTint and 0x00FFFFFF, 0)
    }

    fun setAmbientColor(targetColor: Int) {
        if (targetColor == currentTint) return
        animator?.cancel()
        val start = currentTint
        animator = ValueAnimator.ofObject(evaluator, start, targetColor).apply {
            duration = 260L
            interpolator = DecelerateInterpolator()
            addUpdateListener {
                currentTint = it.animatedValue as Int
                paint.colorFilter = LightingColorFilter(currentTint and 0x00FFFFFF, 0)
                invalidate()
            }
            start()
        }
    }

    fun resetToNeutral() {
        setAmbientColor(neutralTint)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        destRect.set(0f, 0f, w.toFloat(), h.toFloat())
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        animator?.cancel()
        animator = null
    }

    override fun onDraw(canvas: Canvas) {
        canvas.drawColor(Color.BLACK)
        if (width <= 0 || height <= 0) return
        canvas.drawBitmap(glowMaskBitmap, null, destRect, paint)
    }
}
