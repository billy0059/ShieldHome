package tw.shield.home.ui

import android.app.Dialog
import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.net.Uri
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import tw.shield.home.R
import tw.shield.home.data.TvAppInfo

/**
 * Clean TV action dialog opened via long-press OK on any Dock or All Apps tile.
 */
class AppActionDialog(
    context: Context,
    app: TvAppInfo,
    inDock: Boolean,
    dockIndex: Int,
    dockCount: Int,
    isHidden: Boolean,
    onToggleDock: () -> Unit,
    onMoveDockLeft: () -> Unit,
    onMoveDockRight: () -> Unit,
    onOpenDockEditor: () -> Unit,
    onToggleHidden: () -> Unit
) : Dialog(context, R.style.Theme_ShieldHome_Dialog) {

    init {
        val density = context.resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()

        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = ContextCompat.getDrawable(context, R.drawable.bg_dialog_panel)
            setPadding(dp(22), dp(20), dp(22), dp(18))
            layoutParams = ViewGroup.LayoutParams(dp(340), ViewGroup.LayoutParams.WRAP_CONTENT)
        }

        val title = TextView(context).apply {
            text = app.label
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(ContextCompat.getColor(context, R.color.text_primary))
            setPadding(dp(8), 0, dp(8), dp(14))
        }
        root.addView(title)

        val rows = mutableListOf<Pair<String, () -> Unit>>()
        if (!inDock || dockCount > 1) {
            rows.add(
                (if (inDock) "移出底部快捷列" else "加入底部快捷列") to {
                    onToggleDock()
                    dismiss()
                }
            )
        }
        if (inDock && dockIndex > 0) {
            rows.add("快捷列往左移" to { onMoveDockLeft(); dismiss() })
        }
        if (inDock && dockIndex in 0 until dockCount - 1) {
            rows.add("快捷列往右移" to { onMoveDockRight(); dismiss() })
        }
        rows.add("編輯全部快捷列 App…" to { dismiss(); onOpenDockEditor() })
        rows.add(
            (if (isHidden) "在全部 App 取消隱藏" else "在全部 App 隱藏") to {
                onToggleHidden()
                dismiss()
            }
        )
        rows.add(
            "應用程式資訊" to {
                try {
                    val i = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                        data = Uri.fromParts("package", app.packageName, null)
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    context.startActivity(i)
                } catch (_: Exception) {
                }
                dismiss()
            }
        )

        var firstRow: TextView? = null
        for ((label, action) in rows) {
            val item = TextView(context).apply {
                text = label
                isFocusable = true
                isClickable = true
                gravity = Gravity.CENTER_VERTICAL
                background = ContextCompat.getDrawable(context, R.drawable.bg_menu_item)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                setTextColor(ContextCompat.getColor(context, R.color.text_primary))
                setPadding(dp(14), dp(11), dp(14), dp(11))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    bottomMargin = dp(6)
                }
                setOnClickListener { action() }
            }
            if (firstRow == null) firstRow = item
            root.addView(item)
        }

        setContentView(root)
        firstRow?.requestFocus()
    }
}
