package tw.shield.home.ui

import android.content.Context
import android.graphics.Outline
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.ImageView
import androidx.core.content.ContextCompat
import tw.shield.home.R
import tw.shield.home.data.TvAppInfo

/**
 * Clean 16:9 rounded Android TV app tile with subtle spring-like focus lift and translucent glass ring.
 */
object AppTileFactory {

    fun createTile(
        context: Context,
        app: TvAppInfo,
        widthDp: Int,
        heightDp: Int,
        onFocused: ((TvAppInfo, Boolean) -> Unit)? = null,
        onClick: (TvAppInfo) -> Unit,
        onLongClick: (TvAppInfo) -> Boolean
    ): FrameLayout {
        val density = context.resources.displayMetrics.density
        val w = (widthDp * density).toInt()
        val h = (heightDp * density).toInt()
        val radiusPx = 12f * density

        val tile = FrameLayout(context).apply {
            isFocusable = true
            isFocusableInTouchMode = false
            isClickable = true
            isLongClickable = true
            clipChildren = true
            clipToOutline = true
            setBackgroundColor(ContextCompat.getColor(context, R.color.surface_card))
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, radiusPx)
                }
            }
            layoutParams = FrameLayout.LayoutParams(w, h)
        }

        val imageView = ImageView(context).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
            if (app.banner != null) {
                scaleType = ImageView.ScaleType.CENTER_CROP
                setImageDrawable(app.banner)
            } else {
                scaleType = ImageView.ScaleType.CENTER_INSIDE
                val pad = (16 * density).toInt()
                setPadding(pad, pad, pad, pad)
                setBackgroundColor(app.ambientColor)
                setImageDrawable(app.icon)
            }
        }
        tile.addView(imageView)

        val ring = View(context).apply {
            background = ContextCompat.getDrawable(context, R.drawable.bg_app_tile_ring)
            isDuplicateParentStateEnabled = true
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }
        tile.addView(ring)

        tile.setOnFocusChangeListener { v, hasFocus ->
            v.animate()
                .scaleX(if (hasFocus) 1.07f else 1.0f)
                .scaleY(if (hasFocus) 1.07f else 1.0f)
                .setDuration(140L)
                .start()
            v.elevation = if (hasFocus) 10f * density else 0f
            onFocused?.invoke(app, hasFocus)
        }
        tile.setOnClickListener { onClick(app) }
        tile.setOnLongClickListener { onLongClick(app) }

        return tile
    }

    fun dp(context: Context, value: Int): Int =
        TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            context.resources.displayMetrics
        ).toInt()
}
