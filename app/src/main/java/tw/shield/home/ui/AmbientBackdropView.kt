package tw.shield.home.ui

import android.animation.ArgbEvaluator
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View
import android.view.animation.DecelerateInterpolator

/**
 * CleanYourTV-style pitch-black background with a very subtle, restrained ambient radial glow
 * sampled from the focused app tile's banner artwork.
 */
class AmbientBackdropView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private val neutralTint = Color.rgb(22, 24, 28)
    private var currentTint = neutralTint
    private var animator: ValueAnimator? = null
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var shaderDirty = true

    fun setAmbientColor(targetColor: Int) {
        if (targetColor == currentTint) return
        animator?.cancel()
        val start = currentTint
        animator = ValueAnimator.ofObject(ArgbEvaluator(), start, targetColor).apply {
            duration = 320L
            interpolator = DecelerateInterpolator()
            addUpdateListener {
                currentTint = it.animatedValue as Int
                shaderDirty = true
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
        shaderDirty = true
    }

    override fun onDraw(canvas: Canvas) {
        canvas.drawColor(Color.BLACK)
        if (width <= 0 || height <= 0) return

        if (shaderDirty) {
            val centerColor = Color.argb(
                92,
                Color.red(currentTint),
                Color.green(currentTint),
                Color.blue(currentTint)
            )
            val midColor = Color.argb(
                36,
                Color.red(currentTint),
                Color.green(currentTint),
                Color.blue(currentTint)
            )
            paint.shader = RadialGradient(
                width * 0.5f,
                height * 0.88f,
                width * 0.65f,
                intArrayOf(centerColor, midColor, Color.TRANSPARENT),
                floatArrayOf(0f, 0.45f, 1f),
                Shader.TileMode.CLAMP
            )
            shaderDirty = false
        }
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), paint)
    }
}
