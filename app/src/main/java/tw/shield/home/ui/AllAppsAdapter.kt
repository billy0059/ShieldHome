package tw.shield.home.ui

import android.graphics.Color
import android.graphics.Outline
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.SoundEffectConstants
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.RecyclerView
import tw.shield.home.R
import tw.shield.home.data.TvAppInfo

/**
 * Clean 5-column All Apps RecyclerView adapter for the TV drawer overlay.
 * Makes itemView itself the focusable target with deterministic D-Pad grid navigation and
 * explicit focus styling so selection always updates cleanly on Android TV.
 */
class AllAppsAdapter(
    private val spanCount: Int,
    private val onAppClick: (TvAppInfo) -> Unit,
    private val onAppLongClick: (TvAppInfo) -> Boolean,
    private val onNavigateToPosition: (Int) -> Unit,
    private val onNavigateUpOut: () -> Unit
) : RecyclerView.Adapter<AllAppsAdapter.Holder>() {

    companion object {
        private val TF_BOLD: Typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        private val TF_REGULAR: Typeface = Typeface.DEFAULT
    }

    private var items: List<TvAppInfo> = emptyList()

    init {
        setHasStableIds(true)
    }

    fun submitList(apps: List<TvAppInfo>) {
        items = apps
        notifyDataSetChanged()
    }

    override fun getItemCount(): Int = items.size

    override fun getItemId(position: Int): Long = items[position].packageName.hashCode().toLong()

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val ctx = parent.context
        val density = ctx.resources.displayMetrics.density
        val radiusPx = 12f * density

        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            isFocusable = true
            isFocusableInTouchMode = false
            isClickable = true
            isLongClickable = true
            clipChildren = false
            clipToPadding = false
            val padH = AppTileFactory.dp(ctx, 4)
            setPadding(padH, AppTileFactory.dp(ctx, 4), padH, AppTileFactory.dp(ctx, 6))
            layoutParams = RecyclerView.LayoutParams(
                RecyclerView.LayoutParams.MATCH_PARENT,
                RecyclerView.LayoutParams.WRAP_CONTENT
            )
        }

        val focusFrame = FrameLayout(ctx).apply {
            val framePad = AppTileFactory.dp(ctx, 3)
            setPadding(framePad, framePad, framePad, framePad)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }

        val cardWrap = FrameLayout(ctx).apply {
            clipChildren = true
            clipToOutline = true
            setBackgroundColor(ContextCompat.getColor(ctx, R.color.surface_card))
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, radiusPx)
                }
            }
            layoutParams = FrameLayout.LayoutParams(
                AppTileFactory.dp(ctx, 142),
                AppTileFactory.dp(ctx, 80)
            )
        }

        val imageView = ImageView(ctx).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }
        cardWrap.addView(imageView)

        val ring = View(ctx).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }
        cardWrap.addView(ring)
        focusFrame.addView(cardWrap)

        val label = TextView(ctx).apply {
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setTextColor(ContextCompat.getColor(ctx, R.color.text_secondary))
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(
                AppTileFactory.dp(ctx, 146),
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = AppTileFactory.dp(ctx, 4)
            }
        }

        root.addView(focusFrame)
        root.addView(label)

        val focusedFrameBg = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 15f * density
            setColor(Color.parseColor("#FF000000"))
            setStroke((2.5f * density).toInt().coerceAtLeast(2), Color.parseColor("#FF6BA3D6"))
        }
        val focusedRingBg = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 12f * density
            setColor(Color.TRANSPARENT)
            setStroke((1.5f * density).toInt().coerceAtLeast(1), Color.parseColor("#CCFFFFFF"))
        }
        val unfocusedRingBg = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 12f * density
            setColor(Color.TRANSPARENT)
            setStroke((1f * density).toInt().coerceAtLeast(1), Color.parseColor("#1AFFFFFF"))
        }

        val holder = Holder(root, focusFrame, cardWrap, imageView, ring, label, focusedFrameBg, focusedRingBg, unfocusedRingBg)

        root.setOnFocusChangeListener { _, hasFocus ->
            applyFocusVisuals(holder, hasFocus, animate = true)
        }

        root.setOnClickListener {
            val pos = holder.bindingAdapterPosition
            if (pos != RecyclerView.NO_POSITION) {
                onAppClick(items[pos])
            }
        }

        root.setOnLongClickListener {
            val pos = holder.bindingAdapterPosition
            if (pos != RecyclerView.NO_POSITION) {
                onAppLongClick(items[pos])
            } else {
                false
            }
        }

        root.setOnKeyListener { v, keyCode, event ->
            if (event.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
            val pos = holder.bindingAdapterPosition
            if (pos == RecyclerView.NO_POSITION) return@setOnKeyListener false
            val count = items.size
            when (keyCode) {
                KeyEvent.KEYCODE_DPAD_UP -> {
                    v.playSoundEffect(SoundEffectConstants.NAVIGATION_UP)
                    if (pos < spanCount) {
                        onNavigateUpOut()
                    } else {
                        onNavigateToPosition(pos - spanCount)
                    }
                    true
                }
                KeyEvent.KEYCODE_DPAD_DOWN -> {
                    val nextRowStart = (pos / spanCount + 1) * spanCount
                    if (nextRowStart < count) {
                        v.playSoundEffect(SoundEffectConstants.NAVIGATION_DOWN)
                        onNavigateToPosition((pos + spanCount).coerceAtMost(count - 1))
                    }
                    true
                }
                KeyEvent.KEYCODE_DPAD_LEFT -> {
                    if (pos % spanCount > 0) {
                        v.playSoundEffect(SoundEffectConstants.NAVIGATION_LEFT)
                        onNavigateToPosition(pos - 1)
                    }
                    true
                }
                KeyEvent.KEYCODE_DPAD_RIGHT -> {
                    if (pos % spanCount < spanCount - 1 && pos + 1 < count) {
                        v.playSoundEffect(SoundEffectConstants.NAVIGATION_RIGHT)
                        onNavigateToPosition(pos + 1)
                    }
                    true
                }
                KeyEvent.KEYCODE_MENU -> {
                    onAppLongClick(items[pos])
                    true
                }
                else -> false
            }
        }

        return holder
    }

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val app = items[position]
        val density = holder.itemView.resources.displayMetrics.density
        holder.label.text = app.label

        if (app.banner != null) {
            holder.imageView.scaleType = ImageView.ScaleType.CENTER_CROP
            holder.imageView.setPadding(0, 0, 0, 0)
            holder.imageView.setBackgroundColor(Color.TRANSPARENT)
            holder.imageView.setImageDrawable(app.banner)
        } else {
            holder.imageView.scaleType = ImageView.ScaleType.CENTER_INSIDE
            val pad = (16 * density).toInt()
            holder.imageView.setPadding(pad, pad, pad, pad)
            holder.imageView.setBackgroundColor(app.ambientColor)
            holder.imageView.setImageDrawable(app.icon)
        }

        applyFocusVisuals(holder, holder.itemView.isFocused, animate = false)
    }

    private fun applyFocusVisuals(holder: Holder, focused: Boolean, animate: Boolean) {
        val ctx = holder.itemView.context
        val density = ctx.resources.displayMetrics.density
        val targetScale = if (focused) 1.06f else 1.0f

        holder.focusFrame.animate().cancel()
        if (animate) {
            holder.focusFrame.animate()
                .scaleX(targetScale)
                .scaleY(targetScale)
                .setDuration(120L)
                .start()
        } else {
            holder.focusFrame.scaleX = targetScale
            holder.focusFrame.scaleY = targetScale
        }

        holder.focusFrame.elevation = if (focused) 10f * density else 0f
        holder.focusFrame.background = if (focused) holder.focusedFrameBg else null
        holder.ring.background = if (focused) holder.focusedRingBg else holder.unfocusedRingBg

        holder.label.setTextColor(
            ContextCompat.getColor(
                ctx,
                if (focused) R.color.text_primary else R.color.text_secondary
            )
        )
        holder.label.typeface = if (focused) TF_BOLD else TF_REGULAR
    }

    class Holder(
        root: LinearLayout,
        val focusFrame: FrameLayout,
        val cardWrap: FrameLayout,
        val imageView: ImageView,
        val ring: View,
        val label: TextView,
        val focusedFrameBg: GradientDrawable,
        val focusedRingBg: GradientDrawable,
        val unfocusedRingBg: GradientDrawable
    ) : RecyclerView.ViewHolder(root)
}
