package tw.shield.home.ui

import android.app.Dialog
import android.content.Context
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
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import tw.shield.home.R
import tw.shield.home.data.TvAppInfo

/**
 * Clean Android TV dialog for adding, removing, and reordering apps on the Home default apps shelf (Dock).
 */
class DockEditorDialog(
    context: Context,
    private val allApps: List<TvAppInfo>,
    initialDockPackages: List<String>,
    private val onDockUpdated: (List<String>) -> Unit,
    private val onResetDefaults: () -> List<String>
) : Dialog(context, R.style.Theme_ShieldHome_Dialog) {

    companion object {
        private const val MAX_DOCK_APPS = 7
    }

    private val dockPackages = initialDockPackages.distinct().take(MAX_DOCK_APPS).toMutableList()
    private lateinit var tvStatus: TextView
    private lateinit var btnReset: TextView
    private lateinit var btnDone: TextView
    private lateinit var recyclerView: RecyclerView
    private lateinit var adapter: DockEditorAdapter

    init {
        buildUi()
    }

    private fun buildUi() {
        val density = context.resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()

        val panel = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = ContextCompat.getDrawable(context, R.drawable.bg_dialog_panel)
            setPadding(dp(24), dp(20), dp(24), dp(18))
            layoutParams = ViewGroup.LayoutParams(dp(640), dp(500))
        }

        // Header row: title + Done/Reset pills
        val headerRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = dp(6)
            }
        }

        val titleCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val tvTitle = TextView(context).apply {
            text = context.getString(R.string.title_edit_dock)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
            typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
            setTextColor(ContextCompat.getColor(context, R.color.text_primary))
        }
        val tvHint = TextView(context).apply {
            text = context.getString(R.string.hint_edit_dock)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
            setPadding(0, dp(3), 0, 0)
        }
        titleCol.addView(tvTitle)
        titleCol.addView(tvHint)
        headerRow.addView(titleCol)

        btnReset = makeHeaderButton(context.getString(R.string.btn_reset_dock)) {
            val defaults = onResetDefaults()
            dockPackages.clear()
            dockPackages.addAll(defaults.distinct().take(MAX_DOCK_APPS))
            refreshList(focusPosition = 0, statusOverride = "已恢復預設常用 App")
        }
        btnDone = makeHeaderButton(context.getString(R.string.btn_done)) {
            dismiss()
        }

        val downToList = View.OnKeyListener { _, keyCode, event ->
            if (event.action == KeyEvent.ACTION_DOWN && keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                focusListPosition(0)
                true
            } else {
                false
            }
        }
        btnReset.setOnKeyListener(downToList)
        btnDone.setOnKeyListener(downToList)
        btnReset.nextFocusRightId = View.generateViewId().also { btnDone.id = it }
        btnDone.nextFocusLeftId = View.generateViewId().also { btnReset.id = it }

        headerRow.addView(btnReset)
        headerRow.addView(btnDone)
        panel.addView(headerRow)

        tvStatus = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setTextColor(Color.parseColor("#6BA3D6"))
            setPadding(dp(4), dp(4), dp(4), dp(10))
        }
        panel.addView(tvStatus)

        recyclerView = RecyclerView(context).apply {
            layoutManager = LinearLayoutManager(context)
            itemAnimator = null
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        }
        adapter = DockEditorAdapter()
        recyclerView.adapter = adapter
        panel.addView(recyclerView)

        setContentView(panel)
        refreshList(focusPosition = 0)
    }

    private fun makeHeaderButton(label: String, onClick: () -> Unit): TextView {
        val dp = { v: Int -> (v * context.resources.displayMetrics.density).toInt() }
        return TextView(context).apply {
            text = label
            isFocusable = true
            isClickable = true
            gravity = Gravity.CENTER
            background = ContextCompat.getDrawable(context, R.drawable.bg_pill_button)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(ContextCompat.getColor(context, R.color.text_primary))
            setPadding(dp(14), dp(7), dp(14), dp(7))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                marginStart = dp(8)
            }
            setOnClickListener { onClick() }
        }
    }

    private fun buildOrderedRows(): List<TvAppInfo> {
        val byPkg = allApps.associateBy { it.packageName }
        val pinned = dockPackages.mapNotNull { byPkg[it] }
        val pinnedSet = pinned.map { it.packageName }.toSet()
        val unpinned = allApps.filterNot { it.packageName in pinnedSet }
        return pinned + unpinned
    }

    private fun refreshList(focusPosition: Int?, statusOverride: String? = null) {
        val rows = buildOrderedRows()
        adapter.update(rows, dockPackages.toList())
        tvStatus.text = statusOverride ?: "已釘選 ${dockPackages.size} / $MAX_DOCK_APPS 個常用 App"
        if (focusPosition != null && rows.isNotEmpty()) {
            focusListPosition(focusPosition.coerceIn(0, rows.lastIndex))
        }
    }

    private fun focusListPosition(pos: Int) {
        recyclerView.scrollToPosition(pos)
        recyclerView.post {
            val vh = recyclerView.findViewHolderForAdapterPosition(pos)
            if (vh != null) {
                vh.itemView.requestFocus()
            } else {
                recyclerView.post {
                    recyclerView.findViewHolderForAdapterPosition(pos)?.itemView?.requestFocus()
                }
            }
        }
    }

    private fun handleToggle(app: TvAppInfo, currentPos: Int) {
        val idx = dockPackages.indexOf(app.packageName)
        if (idx >= 0) {
            if (dockPackages.size <= 1) {
                tvStatus.text = "快捷列至少需保留 1 個 App"
                return
            }
            dockPackages.removeAt(idx)
            onDockUpdated(dockPackages.toList())
            // Keep focus at the same row so user can quickly remove adjacent apps
            refreshList(
                focusPosition = currentPos,
                statusOverride = "已移出 ${app.label}（目前 ${dockPackages.size} / $MAX_DOCK_APPS）"
            )
        } else {
            if (dockPackages.size >= MAX_DOCK_APPS) {
                tvStatus.text = "最多可釘選 $MAX_DOCK_APPS 個 App，請先移除其他項目"
                return
            }
            dockPackages.add(app.packageName)
            val newPinnedIndex = dockPackages.lastIndex
            onDockUpdated(dockPackages.toList())
            // Follow focus to the newly pinned slot so user sees its slot and can reorder with Left/Right
            refreshList(
                focusPosition = newPinnedIndex,
                statusOverride = "已加入 ${app.label}（快捷列 #${newPinnedIndex + 1}）"
            )
        }
    }

    private fun handleMove(app: TvAppInfo, delta: Int) {
        val idx = dockPackages.indexOf(app.packageName)
        if (idx < 0) return
        val target = idx + delta
        if (target !in dockPackages.indices) return
        val tmp = dockPackages[target]
        dockPackages[target] = dockPackages[idx]
        dockPackages[idx] = tmp
        onDockUpdated(dockPackages.toList())
        refreshList(
            focusPosition = target,
            statusOverride = "${app.label} 已移至快捷列 #${target + 1}"
        )
    }

    private inner class DockEditorAdapter : RecyclerView.Adapter<DockEditorAdapter.RowHolder>() {
        private var rows: List<TvAppInfo> = emptyList()
        private var pinnedOrder: List<String> = emptyList()

        fun update(newRows: List<TvAppInfo>, newPinnedOrder: List<String>) {
            rows = newRows
            pinnedOrder = newPinnedOrder
            notifyDataSetChanged()
        }

        override fun getItemCount(): Int = rows.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RowHolder {
            val ctx = parent.context
            val density = ctx.resources.displayMetrics.density
            fun dp(v: Int) = (v * density).toInt()

            val row = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                isFocusable = true
                isFocusableInTouchMode = false
                isClickable = true
                background = ContextCompat.getDrawable(ctx, R.drawable.bg_menu_item)
                setPadding(dp(12), dp(8), dp(14), dp(8))
                layoutParams = RecyclerView.LayoutParams(
                    RecyclerView.LayoutParams.MATCH_PARENT,
                    RecyclerView.LayoutParams.WRAP_CONTENT
                ).apply {
                    bottomMargin = dp(5)
                }
            }

            val badge = TextView(ctx).apply {
                gravity = Gravity.CENTER
                fontFeatureSettings = "tnum"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                layoutParams = LinearLayout.LayoutParams(dp(34), dp(24)).apply {
                    marginEnd = dp(10)
                }
            }

            val thumbRadius = 6f * density
            val thumbWrap = FrameLayout(ctx).apply {
                clipToOutline = true
                outlineProvider = object : ViewOutlineProvider() {
                    override fun getOutline(view: View, outline: Outline) {
                        outline.setRoundRect(0, 0, view.width, view.height, thumbRadius)
                    }
                }
                layoutParams = LinearLayout.LayoutParams(dp(48), dp(27)).apply {
                    marginEnd = dp(12)
                }
            }
            val thumbImg = ImageView(ctx).apply {
                layoutParams = FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT
                )
            }
            thumbWrap.addView(thumbImg)

            val label = TextView(ctx).apply {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                setTextColor(ContextCompat.getColor(ctx, R.color.text_primary))
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }

            val actionHint = TextView(ctx).apply {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                gravity = Gravity.END
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    marginStart = dp(10)
                }
            }

            row.addView(badge)
            row.addView(thumbWrap)
            row.addView(label)
            row.addView(actionHint)

            return RowHolder(row, badge, thumbImg, label, actionHint)
        }

        override fun onBindViewHolder(holder: RowHolder, position: Int) {
            val app = rows[position]
            val dockIdx = pinnedOrder.indexOf(app.packageName)
            val isPinned = dockIdx >= 0
            val density = holder.itemView.resources.displayMetrics.density

            holder.label.text = app.label

            if (app.banner != null) {
                holder.thumbImg.scaleType = ImageView.ScaleType.CENTER_CROP
                holder.thumbImg.setPadding(0, 0, 0, 0)
                holder.thumbImg.setBackgroundColor(Color.TRANSPARENT)
                holder.thumbImg.setImageDrawable(app.banner)
            } else {
                holder.thumbImg.scaleType = ImageView.ScaleType.CENTER_INSIDE
                val pad = (4 * density).toInt()
                holder.thumbImg.setPadding(pad, pad, pad, pad)
                holder.thumbImg.setBackgroundColor(app.ambientColor)
                holder.thumbImg.setImageDrawable(app.icon)
            }

            if (isPinned) {
                holder.badge.text = "#${dockIdx + 1}"
                holder.badge.setTextColor(Color.BLACK)
                holder.badge.typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                holder.badge.background = GradientDrawable().apply {
                    cornerRadius = 12f * density
                    setColor(Color.parseColor("#E5E5EA"))
                }
            } else {
                holder.badge.text = "○"
                holder.badge.setTextColor(ContextCompat.getColor(context, R.color.text_dim))
                holder.badge.typeface = Typeface.DEFAULT
                holder.badge.background = null
            }

            fun updateActionHint(focused: Boolean) {
                if (isPinned) {
                    if (focused) {
                        val arrows = buildString {
                            if (dockIdx > 0) append("◀ ")
                            append("移出")
                            if (dockIdx < pinnedOrder.lastIndex) append(" ▶")
                        }
                        holder.actionHint.text = arrows
                        holder.actionHint.setTextColor(Color.parseColor("#6BA3D6"))
                    } else {
                        holder.actionHint.text = "已釘選"
                        holder.actionHint.setTextColor(Color.parseColor("#78B894"))
                    }
                } else {
                    holder.actionHint.text = if (focused) "按確認加入" else "未加入"
                    holder.actionHint.setTextColor(
                        ContextCompat.getColor(
                            context,
                            if (focused) R.color.text_primary else R.color.text_muted
                        )
                    )
                }
            }
            updateActionHint(holder.itemView.isFocused)

            holder.itemView.setOnFocusChangeListener { _, hasFocus ->
                updateActionHint(hasFocus)
            }

            holder.itemView.setOnClickListener {
                val pos = holder.bindingAdapterPosition
                if (pos != RecyclerView.NO_POSITION) {
                    handleToggle(rows[pos], pos)
                }
            }

            holder.itemView.setOnKeyListener { v, keyCode, event ->
                if (event.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
                val pos = holder.bindingAdapterPosition
                if (pos == RecyclerView.NO_POSITION) return@setOnKeyListener false
                when (keyCode) {
                    KeyEvent.KEYCODE_DPAD_LEFT -> {
                        if (isPinned) {
                            v.playSoundEffect(SoundEffectConstants.NAVIGATION_LEFT)
                            handleMove(rows[pos], -1)
                        }
                        true
                    }
                    KeyEvent.KEYCODE_DPAD_RIGHT -> {
                        if (isPinned) {
                            v.playSoundEffect(SoundEffectConstants.NAVIGATION_RIGHT)
                            handleMove(rows[pos], +1)
                        }
                        true
                    }
                    KeyEvent.KEYCODE_DPAD_UP -> {
                        v.playSoundEffect(SoundEffectConstants.NAVIGATION_UP)
                        if (pos == 0) {
                            btnDone.requestFocus()
                            true
                        } else {
                            focusListPosition(pos - 1)
                            true
                        }
                    }
                    KeyEvent.KEYCODE_DPAD_DOWN -> {
                        if (pos < rows.lastIndex) {
                            v.playSoundEffect(SoundEffectConstants.NAVIGATION_DOWN)
                            focusListPosition(pos + 1)
                        }
                        true
                    }
                    else -> false
                }
            }
        }

        inner class RowHolder(
            itemView: View,
            val badge: TextView,
            val thumbImg: ImageView,
            val label: TextView,
            val actionHint: TextView
        ) : RecyclerView.ViewHolder(itemView)
    }
}
