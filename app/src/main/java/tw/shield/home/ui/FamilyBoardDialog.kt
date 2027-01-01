package tw.shield.home.ui

import android.app.Dialog
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import tw.shield.home.R
import tw.shield.home.net.QrCodeGenerator
import tw.shield.home.notes.FamilyNote
import tw.shield.home.notes.FamilyNoteRepository

/**
 * TV modal displaying the scannable 4G/5G mobile Family Board QR Code (Apps Script ?page=board)
 * alongside active family notes that can also be checked off right from the TV remote.
 */
class FamilyBoardDialog(
    context: Context,
    private val scope: CoroutineScope,
    private val bridgeUrl: String?,
    private val initialNotes: List<FamilyNote>,
    private val onTogglePin: suspend (String) -> List<FamilyNote>?,
    private val onDeleteNote: suspend (String) -> List<FamilyNote>?,
    private val onRefreshNotes: suspend () -> List<FamilyNote>?
) : Dialog(context, R.style.Theme_ShieldHome_Dialog) {

    private var notes: List<FamilyNote> = initialNotes
    private var pendingDeleteId: String? = null
    private lateinit var listContainer: LinearLayout
    private lateinit var tvStatus: TextView
    private lateinit var btnDone: TextView

    init {
        buildUi()
    }

    private fun buildUi() {
        val density = context.resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()

        val panel = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            background = ContextCompat.getDrawable(context, R.drawable.bg_dialog_panel)
            setPadding(dp(24), dp(22), dp(24), dp(20))
            layoutParams = ViewGroup.LayoutParams(dp(720), dp(430))
        }

        // Left: Scannable QR Code for ?page=board
        val left = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(dp(215), LinearLayout.LayoutParams.MATCH_PARENT).apply {
                marginEnd = dp(22)
            }
        }

        val qrWrap = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(Color.WHITE)
            setPadding(dp(10), dp(10), dp(10), dp(10))
            layoutParams = LinearLayout.LayoutParams(dp(190), dp(190))
        }
        val qrImg = ImageView(context).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.MATCH_PARENT
            )
        }
        qrWrap.addView(qrImg)
        left.addView(qrWrap)

        val boardUrl = bridgeUrl?.let { FamilyNoteRepository.buildMobileBoardUrl(it) }
        val tvQrHint = TextView(context).apply {
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setLineSpacing(dp(3).toFloat(), 1f)
            setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
            setPadding(0, dp(12), 0, 0)
            text = if (boardUrl != null) {
                "手機掃描 QR Code 開啟留言板\n可「加入主畫面」隨時留言\n不限同一個 Wi-Fi"
            } else {
                "尚未設定 Google 日曆橋接網址\n請先於「日曆／天氣」貼上網址"
            }
        }
        left.addView(tvQrHint)

        if (boardUrl != null) {
            try {
                qrImg.setImageBitmap(QrCodeGenerator.renderBitmap(boardUrl, pixelSize = 360))
            } catch (_: Exception) {
                qrWrap.visibility = View.GONE
            }
        } else {
            qrWrap.visibility = View.GONE
        }
        panel.addView(left)

        // Right: Active notes + Refresh/Done buttons
        val right = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f)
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
        val tvTitle = TextView(context).apply {
            text = "留言板"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 19f)
            typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
            setTextColor(ContextCompat.getColor(context, R.color.text_primary))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        headerRow.addView(tvTitle)

        val btnRefresh = makeButton("重新整理") {
            tvStatus.text = "同步留言中…"
            scope.launch {
                val fresh = onRefreshNotes()
                if (fresh != null) {
                    notes = fresh
                    renderNotesList()
                    tvStatus.text = "已更新（共 ${notes.size} 則留言）"
                } else {
                    tvStatus.text = "目前無法連線，顯示快取內容"
                }
            }
        }
        btnDone = makeButton(context.getString(R.string.btn_done)) { dismiss() }
        headerRow.addView(btnRefresh)
        headerRow.addView(btnDone)
        right.addView(headerRow)

        tvStatus = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setTextColor(Color.parseColor("#6BA3D6"))
            setPadding(0, 0, 0, dp(10))
            text = if (notes.isEmpty()) "目前沒有留言" else "共 ${notes.size} 則留言 · 可用遙控器釘選或清除"
        }
        right.addView(tvStatus)

        val scroll = ScrollView(context).apply {
            isVerticalScrollBarEnabled = true
            isVerticalFadingEdgeEnabled = true
            setFadingEdgeLength(dp(18))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        }
        listContainer = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        scroll.addView(listContainer)
        right.addView(scroll)
        panel.addView(right)

        val dialogW = dp(740)
        val dialogH = dp(420)
        setContentView(panel, ViewGroup.LayoutParams(dialogW, dialogH))
        window?.setLayout(dialogW, dialogH)
        renderNotesList()
        btnDone.requestFocus()
    }

    private fun renderNotesList() {
        val density = context.resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()

        listContainer.removeAllViews()
        if (notes.isEmpty()) {
            val empty = TextView(context).apply {
                text = "目前沒有任何留言。\n掃描左側 QR Code 即可從手機留言到電視！"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                setLineSpacing(dp(4).toFloat(), 1f)
                setTextColor(ContextCompat.getColor(context, R.color.text_muted))
                setPadding(dp(4), dp(16), dp(4), dp(12))
            }
            listContainer.addView(empty)
            return
        }

        val now = System.currentTimeMillis()
        for (note in notes) {
            val accent = try {
                Color.parseColor(note.colorHex)
            } catch (_: Exception) {
                Color.parseColor("#6BA3D6")
            }
            val fresh = note.isFresh(now)

            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = GradientDrawable().apply {
                    cornerRadius = dp(12).toFloat()
                    setColor(
                        Color.argb(
                            if (fresh) 36 else 24,
                            Color.red(accent),
                            Color.green(accent),
                            Color.blue(accent)
                        )
                    )
                    setStroke(
                        dp(1),
                        Color.argb(
                            if (fresh) 88 else 48,
                            Color.red(accent),
                            Color.green(accent),
                            Color.blue(accent)
                        )
                    )
                }
                setPadding(dp(12), dp(10), dp(10), dp(10))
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
                    setColor(accent)
                }
                layoutParams = LinearLayout.LayoutParams(dp(3), dp(36)).apply {
                    marginEnd = dp(10)
                }
            }
            row.addView(bar)

            val col = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }

            val pinStr = if (note.pinned) "📌 " else ""
            val freshDot = if (fresh) "● " else ""
            val expiryStr = note.expiryLabel(now)
            val expirySuffix = if (expiryStr.isNotEmpty()) " · $expiryStr" else ""
            val meta = TextView(context).apply {
                text = "$pinStr${note.icon} ${note.author} · $freshDot${note.relativeTimeLabel(now)}$expirySuffix"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                setTextColor(
                    if (fresh) Color.parseColor("#9CD2FF")
                    else ContextCompat.getColor(context, R.color.text_secondary)
                )
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }
            val body = TextView(context).apply {
                text = note.text
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                setLineSpacing(dp(2).toFloat(), 1f)
                setTextColor(ContextCompat.getColor(context, R.color.text_primary))
                setPadding(0, dp(3), 0, 0)
            }
            col.addView(meta)
            col.addView(body)
            row.addView(col)

            val actionsCol = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    marginStart = dp(8)
                }
            }

            val btnPin = makeNoteActionButton(
                label = if (note.pinned) "取消釘選" else "📌 釘選",
                textColor = if (note.pinned) Color.parseColor("#E6C67A") else ContextCompat.getColor(context, R.color.text_secondary)
            ) {
                pendingDeleteId = null
                tvStatus.text = if (note.pinned) "取消釘選中…" else "釘選中…"
                scope.launch {
                    val updated = onTogglePin(note.id)
                    if (updated != null) {
                        notes = updated
                        renderNotesList()
                        tvStatus.text = "已更新釘選狀態（共 ${notes.size} 則留言）"
                        btnDone.requestFocus()
                    } else {
                        tvStatus.text = "釘選失敗（請確認已更新至最新版 Apps Script 部署）"
                    }
                }
            }

            val btnDelete = makeNoteActionButton(
                label = "✓ 清除",
                textColor = Color.parseColor("#78B894")
            ) {}
            btnDelete.setOnFocusChangeListener { _, hasFocus ->
                if (!hasFocus && pendingDeleteId == note.id) {
                    pendingDeleteId = null
                    btnDelete.text = "✓ 清除"
                    btnDelete.setTextColor(Color.parseColor("#78B894"))
                }
            }
            btnDelete.setOnClickListener {
                if (pendingDeleteId != note.id) {
                    pendingDeleteId = note.id
                    btnDelete.text = "確定清除"
                    btnDelete.setTextColor(Color.parseColor("#E8766A"))
                    tvStatus.text = "再按一次「確定清除」將移除此留言"
                    return@setOnClickListener
                }
                pendingDeleteId = null
                tvStatus.text = "正在清除留言…"
                scope.launch {
                    val updated = onDeleteNote(note.id)
                    if (updated != null) {
                        notes = updated
                        renderNotesList()
                        tvStatus.text = "已清除留言（剩餘 ${notes.size} 則）"
                        btnDone.requestFocus()
                    } else {
                        tvStatus.text = "清除失敗，請確認網路連線"
                    }
                }
            }

            actionsCol.addView(btnPin)
            actionsCol.addView(btnDelete)
            row.addView(actionsCol)
            listContainer.addView(row)
        }
    }

    private fun makeNoteActionButton(label: String, textColor: Int, onClick: () -> Unit): TextView {
        val dp = { v: Int -> (v * context.resources.displayMetrics.density).toInt() }
        return TextView(context).apply {
            text = label
            isFocusable = true
            isClickable = true
            gravity = Gravity.CENTER
            background = ContextCompat.getDrawable(context, R.drawable.bg_pill_button)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setTextColor(textColor)
            setPadding(dp(10), dp(6), dp(10), dp(6))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                marginStart = dp(6)
            }
            setOnClickListener { onClick() }
        }
    }

    private fun makeButton(label: String, onClick: () -> Unit): TextView {
        val dp = { v: Int -> (v * context.resources.displayMetrics.density).toInt() }
        return TextView(context).apply {
            text = label
            isFocusable = true
            isClickable = true
            gravity = Gravity.CENTER
            background = ContextCompat.getDrawable(context, R.drawable.bg_pill_button)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setTextColor(ContextCompat.getColor(context, R.color.text_primary))
            setPadding(dp(12), dp(6), dp(12), dp(6))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                marginStart = dp(8)
            }
            setOnClickListener { onClick() }
        }
    }
}
