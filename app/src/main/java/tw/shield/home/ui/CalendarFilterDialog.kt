package tw.shield.home.ui

import android.app.Dialog
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.SoundEffectConstants
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import tw.shield.home.R
import tw.shield.home.calendar.DiscoveredCalendar
import tw.shield.home.data.LauncherPrefs

/**
 * Clean Android TV dialog allowing the user to toggle individual discovered Gmail/family calendars on or off.
 */
class CalendarFilterDialog(
    context: Context,
    private val calendars: List<DiscoveredCalendar>,
    private val prefs: LauncherPrefs,
    private val onFilterChanged: () -> Unit
) : Dialog(context, R.style.Theme_ShieldHome_Dialog) {

    private lateinit var tvStatus: TextView
    private lateinit var btnDone: TextView
    private lateinit var recyclerView: RecyclerView
    private lateinit var adapter: FilterAdapter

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
            layoutParams = ViewGroup.LayoutParams(dp(560), dp(440))
        }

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
            text = "成員與日曆顯示開關"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 19f)
            typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
            setTextColor(ContextCompat.getColor(context, R.color.text_primary))
        }
        val tvHint = TextView(context).apply {
            text = "按確認鍵切換是否顯示於首頁月曆（新共用進來的家人日曆預設自動開啟）"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
            setPadding(0, dp(3), 0, 0)
        }
        titleCol.addView(tvTitle)
        titleCol.addView(tvHint)
        headerRow.addView(titleCol)

        btnDone = TextView(context).apply {
            text = context.getString(R.string.btn_done)
            isFocusable = true
            isClickable = true
            gravity = Gravity.CENTER
            background = ContextCompat.getDrawable(context, R.drawable.bg_pill_button)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(ContextCompat.getColor(context, R.color.text_primary))
            setPadding(dp(14), dp(7), dp(14), dp(7))
            setOnClickListener { dismiss() }
            setOnKeyListener { _, keyCode, event ->
                if (event.action == KeyEvent.ACTION_DOWN && keyCode == KeyEvent.KEYCODE_DPAD_DOWN && calendars.isNotEmpty()) {
                    focusRow(0)
                    true
                } else {
                    false
                }
            }
        }
        headerRow.addView(btnDone)
        panel.addView(headerRow)

        tvStatus = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(Color.parseColor("#6BA3D6"))
            setPadding(dp(2), dp(4), dp(2), dp(10))
        }
        panel.addView(tvStatus)

        if (calendars.isEmpty()) {
            val empty = TextView(context).apply {
                text = "尚未偵測到日曆成員。\n請先透過「日曆／天氣」貼上 Google Apps Script 橋接網址並同步。"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                setLineSpacing(dp(4).toFloat(), 1f)
                setTextColor(ContextCompat.getColor(context, R.color.text_muted))
                setPadding(dp(4), dp(16), dp(4), dp(16))
            }
            panel.addView(empty)
            tvStatus.text = "共 0 個日曆"
            setContentView(panel)
            btnDone.requestFocus()
            return
        }

        recyclerView = RecyclerView(context).apply {
            layoutManager = LinearLayoutManager(context)
            itemAnimator = null
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        }
        adapter = FilterAdapter()
        recyclerView.adapter = adapter
        panel.addView(recyclerView)

        setContentView(panel)
        updateStatus()
        focusRow(0)
    }

    private fun updateStatus() {
        val disabled = prefs.getDisabledCalendarIds()
        val enabledCount = calendars.count { it.id !in disabled }
        tvStatus.text = "已偵測 ${calendars.size} 個日曆 · 目前顯示 $enabledCount 個"
    }

    private fun focusRow(pos: Int) {
        if (!::recyclerView.isInitialized || calendars.isEmpty()) return
        val clamped = pos.coerceIn(0, calendars.lastIndex)
        recyclerView.scrollToPosition(clamped)
        recyclerView.post {
            recyclerView.findViewHolderForAdapterPosition(clamped)?.itemView?.requestFocus()
        }
    }

    private inner class FilterAdapter : RecyclerView.Adapter<FilterAdapter.Holder>() {

        override fun getItemCount(): Int = calendars.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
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
                setPadding(dp(14), dp(11), dp(14), dp(11))
                layoutParams = RecyclerView.LayoutParams(
                    RecyclerView.LayoutParams.MATCH_PARENT,
                    RecyclerView.LayoutParams.WRAP_CONTENT
                ).apply {
                    bottomMargin = dp(6)
                }
            }

            val dot = View(ctx).apply {
                layoutParams = LinearLayout.LayoutParams(dp(12), dp(12)).apply {
                    marginEnd = dp(12)
                }
            }

            val label = TextView(ctx).apply {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                setTextColor(ContextCompat.getColor(ctx, R.color.text_primary))
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }

            val state = TextView(ctx).apply {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                gravity = Gravity.END
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    marginStart = dp(12)
                }
            }

            row.addView(dot)
            row.addView(label)
            row.addView(state)
            return Holder(row, dot, label, state)
        }

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val cal = calendars[position]
            val enabled = cal.id !in prefs.getDisabledCalendarIds()
            val color = try {
                Color.parseColor(cal.colorHex)
            } catch (_: Exception) {
                Color.parseColor("#6BA3D6")
            }

            holder.dot.background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(color)
            }
            holder.dot.alpha = if (enabled) 1f else 0.35f
            holder.label.text = cal.name
            holder.label.alpha = if (enabled) 1f else 0.45f
            holder.state.text = if (enabled) "✓ 顯示中" else "已隱藏"
            holder.state.setTextColor(
                if (enabled) Color.parseColor("#78B894") else ContextCompat.getColor(context, R.color.text_muted)
            )

            holder.itemView.setOnClickListener {
                val pos = holder.bindingAdapterPosition
                if (pos != RecyclerView.NO_POSITION) {
                    prefs.toggleDisabledCalendarId(calendars[pos].id)
                    notifyItemChanged(pos)
                    updateStatus()
                    onFilterChanged()
                }
            }

            holder.itemView.setOnKeyListener { v, keyCode, event ->
                if (event.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
                val pos = holder.bindingAdapterPosition
                if (pos == RecyclerView.NO_POSITION) return@setOnKeyListener false
                when (keyCode) {
                    KeyEvent.KEYCODE_DPAD_UP -> {
                        v.playSoundEffect(SoundEffectConstants.NAVIGATION_UP)
                        if (pos == 0) btnDone.requestFocus() else focusRow(pos - 1)
                        true
                    }
                    KeyEvent.KEYCODE_DPAD_DOWN -> {
                        if (pos < calendars.lastIndex) {
                            v.playSoundEffect(SoundEffectConstants.NAVIGATION_DOWN)
                            focusRow(pos + 1)
                        }
                        true
                    }
                    else -> false
                }
            }
        }

        inner class Holder(
            itemView: View,
            val dot: View,
            val label: TextView,
            val state: TextView
        ) : RecyclerView.ViewHolder(itemView)
    }
}
