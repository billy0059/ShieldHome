package tw.shield.home.ui

import android.app.Dialog
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.content.ContextCompat
import tw.shield.home.R
import tw.shield.home.calendar.CalendarEvent
import java.time.DayOfWeek
import java.time.LocalDate

/**
 * Clean floating TV dialog showing full untruncated event details (time, location, family member)
 * when the user presses OK on a calendar date cell.
 */
class DayEventsDialog(
    context: Context,
    date: LocalDate,
    events: List<CalendarEvent>,
    is24Hour: Boolean,
    showMemberTag: Boolean
) : Dialog(context, R.style.Theme_ShieldHome_Dialog) {

    init {
        val density = context.resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()

        val panel = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = ContextCompat.getDrawable(context, R.drawable.bg_dialog_panel)
            setPadding(dp(24), dp(20), dp(24), dp(18))
            layoutParams = ViewGroup.LayoutParams(dp(500), ViewGroup.LayoutParams.WRAP_CONTENT)
        }

        val today = LocalDate.now()
        val suffix = when (date) {
            today -> " · 今天"
            today.plusDays(1) -> " · 明天"
            else -> ""
        }
        val dow = when (date.dayOfWeek) {
            DayOfWeek.SUNDAY -> "日"
            DayOfWeek.MONDAY -> "一"
            DayOfWeek.TUESDAY -> "二"
            DayOfWeek.WEDNESDAY -> "三"
            DayOfWeek.THURSDAY -> "四"
            DayOfWeek.FRIDAY -> "五"
            DayOfWeek.SATURDAY -> "六"
            else -> ""
        }

        val headerRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = dp(14)
            }
        }

        val tvTitle = TextView(context).apply {
            text = "${date.year} 年 ${date.monthValue} 月 ${date.dayOfMonth} 日（$dow）$suffix"
            fontFeatureSettings = "tnum"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 17.5f)
            typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
            setTextColor(ContextCompat.getColor(context, R.color.text_primary))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(14)
            }
        }
        headerRow.addView(tvTitle)

        val btnClose = TextView(context).apply {
            text = context.getString(R.string.btn_done)
            isFocusable = true
            isClickable = true
            gravity = Gravity.CENTER
            background = ContextCompat.getDrawable(context, R.drawable.bg_pill_button)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setTextColor(ContextCompat.getColor(context, R.color.text_primary))
            setPadding(dp(14), dp(6), dp(14), dp(6))
            setOnClickListener { dismiss() }
        }
        headerRow.addView(btnClose)
        panel.addView(headerRow)

        val scroll = ScrollView(context).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        val list = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        if (events.isEmpty()) {
            val empty = TextView(context).apply {
                text = context.getString(R.string.label_no_events_today)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                setTextColor(ContextCompat.getColor(context, R.color.text_muted))
                setPadding(dp(2), dp(8), dp(2), dp(10))
            }
            list.addView(empty)
        } else {
            for (ev in events) {
                val color = try {
                    Color.parseColor(ev.colorHex)
                } catch (_: Exception) {
                    Color.parseColor("#6BA3D6")
                }

                val item = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    background = GradientDrawable().apply {
                        cornerRadius = dp(10).toFloat()
                        setColor(Color.argb(32, Color.red(color), Color.green(color), Color.blue(color)))
                        setStroke(dp(1), Color.argb(60, Color.red(color), Color.green(color), Color.blue(color)))
                    }
                    setPadding(dp(12), dp(10), dp(12), dp(10))
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply {
                        bottomMargin = dp(8)
                    }
                }

                val bar = View(context).apply {
                    background = GradientDrawable().apply {
                        cornerRadius = dp(2).toFloat()
                        setColor(color)
                    }
                    layoutParams = LinearLayout.LayoutParams(dp(3), dp(34)).apply {
                        marginEnd = dp(10)
                    }
                }
                item.addView(bar)

                val col = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                }

                val tvEvTitle = TextView(context).apply {
                    text = ev.title
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
                    setTextColor(ContextCompat.getColor(context, R.color.text_primary))
                }
                col.addView(tvEvTitle)

                val metaParts = mutableListOf(ev.formattedTimeRange(is24Hour))
                if (ev.location.isNotBlank()) metaParts.add(ev.location)
                if (showMemberTag && ev.sourceName.isNotBlank()) metaParts.add(ev.sourceName)
                val tvMeta = TextView(context).apply {
                    text = metaParts.joinToString(" · ")
                    fontFeatureSettings = "tnum"
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                    setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
                    setPadding(0, dp(2), 0, 0)
                }
                col.addView(tvMeta)

                item.addView(col)
                list.addView(item)
            }
        }

        scroll.addView(list)
        panel.addView(scroll)
        setContentView(panel)
        btnClose.requestFocus()
    }
}
