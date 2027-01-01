package tw.shield.home.ui

import android.app.Dialog
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.util.TypedValue
import android.view.Gravity
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import tw.shield.home.R
import tw.shield.home.calendar.CalendarSource
import tw.shield.home.calendar.DiscoveredCalendar
import tw.shield.home.data.LauncherPrefs
import tw.shield.home.data.TvAppInfo
import tw.shield.home.net.QrCodeGenerator
import tw.shield.home.net.SetupHttpServer
import tw.shield.home.weather.WeatherRepository

/**
 * Minimal TV modal displaying a scannable QR code for the on-demand LAN setup web page.
 * Starts SetupHttpServer on open and immediately shuts it down on close.
 */
class CalendarSetupDialog(
    context: Context,
    private val scope: CoroutineScope,
    private val prefs: LauncherPrefs,
    private val weatherRepo: WeatherRepository,
    private val installedAppsProvider: () -> List<TvAppInfo>,
    private val currentDockPackagesProvider: () -> List<String>,
    private val discoveredCalendarsProvider: () -> List<DiscoveredCalendar>,
    private val onOpenCalendarFilter: () -> Unit,
    private val onOpenFamilyBoard: () -> Unit,
    private val onSyncRequested: suspend () -> Int
) : Dialog(context, R.style.Theme_ShieldHome_Dialog) {

    private var server: SetupHttpServer? = null
    private lateinit var tvStatus: TextView

    init {
        buildUi()
    }

    override fun onStop() {
        super.onStop()
        server?.stop()
        server = null
    }

    private fun buildUi() {
        val density = context.resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()

        val panel = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            background = ContextCompat.getDrawable(context, R.drawable.bg_dialog_panel)
            setPadding(dp(26), dp(24), dp(26), dp(24))
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = ViewGroup.LayoutParams(dp(740), ViewGroup.LayoutParams.WRAP_CONTENT)
        }

        // Left: QR Code on clean white rounded card
        val qrWrap = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(Color.WHITE)
            setPadding(dp(10), dp(10), dp(10), dp(10))
            layoutParams = LinearLayout.LayoutParams(dp(210), dp(210)).apply {
                marginEnd = dp(26)
            }
        }
        val qrImage = ImageView(context).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.MATCH_PARENT
            )
        }
        qrWrap.addView(qrImage)
        panel.addView(qrWrap)

        // Right: Instructions, URL, and quick TV buttons
        val right = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }

        val title = TextView(context).apply {
            text = "手機掃描 QR Code 設定日曆、天氣與快捷列"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
            typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
            setTextColor(ContextCompat.getColor(context, R.color.text_primary))
        }
        right.addView(title)

        val tvUrl = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            fontFeatureSettings = "tnum"
            setTextColor(Color.parseColor("#6BA3D6"))
            setPadding(0, dp(8), 0, dp(6))
        }
        right.addView(tvUrl)

        val desc = TextView(context).apply {
            text = "請確認手機與電視連在同一個 Wi-Fi。掃描後只要貼一次 Google 日曆橋接網址，之後共用進來的 Gmail 日曆都會自動同步；也可切換天氣地點與快捷列。"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setLineSpacing(dp(3).toFloat(), 1f)
            setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
        }
        right.addView(desc)

        tvStatus = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(ContextCompat.getColor(context, R.color.text_muted))
            setPadding(0, dp(10), 0, dp(14))
            val discovered = discoveredCalendarsProvider()
            val disabled = prefs.getDisabledCalendarIds()
            val activeMembers = discovered.count { it.id !in disabled }
            text = if (discovered.isNotEmpty()) {
                "已連結 ${discovered.size} 個成員／日曆（顯示中 $activeMembers 個）"
            } else {
                val count = prefs.getCalendarSources().count { it.enabled }
                "目前啟用 $count 個日曆來源"
            }
        }
        right.addView(tvStatus)

        val btnRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.START
        }

        val btnSync = makeButton("立即同步") {
            tvStatus.text = "同步中…"
            scope.launch {
                val total = onSyncRequested()
                val discovered = discoveredCalendarsProvider()
                tvStatus.text = "同步完成：${discovered.size} 個日曆，共 $total 筆行程"
            }
        }
        val btnMembers = makeButton("成員開關") {
            dismiss()
            onOpenCalendarFilter()
        }
        val btnFamilyBoard = makeButton("留言板 QR") {
            dismiss()
            onOpenFamilyBoard()
        }
        val btnHolidays = makeButton("加台灣假日") {
            val current = prefs.getCalendarSources().toMutableList()
            if (current.none { it.url == LauncherPrefs.TAIWAN_HOLIDAYS_ICS }) {
                current.add(
                    CalendarSource(
                        id = "tw_holidays",
                        name = "台灣國定假日",
                        url = LauncherPrefs.TAIWAN_HOLIDAYS_ICS,
                        colorHex = "#D97766",
                        enabled = true
                    )
                )
                prefs.setCalendarSources(current)
            }
            tvStatus.text = "已加入台灣國定假日，同步中…"
            scope.launch {
                val total = onSyncRequested()
                tvStatus.text = "同步完成，共載入 $total 筆行程"
            }
        }
        val btnClose = makeButton("完成") { dismiss() }

        btnRow.addView(btnSync)
        btnRow.addView(btnMembers)
        btnRow.addView(btnFamilyBoard)
        btnRow.addView(btnHolidays)
        btnRow.addView(btnClose)
        right.addView(btnRow)
        panel.addView(right)

        setContentView(panel)

        // Start on-demand HTTP setup server
        val srv = SetupHttpServer(
            prefs = prefs,
            weatherRepo = weatherRepo,
            installedAppsProvider = installedAppsProvider,
            currentDockPackagesProvider = currentDockPackagesProvider,
            discoveredCalendarsProvider = discoveredCalendarsProvider,
            onConfigUpdated = {
                val count = onSyncRequested()
                tvStatus.post {
                    tvStatus.text = "已從手機更新並同步（共 $count 筆行程）"
                }
                count
            }
        )
        server = srv
        val url = srv.start(scope)
        if (url != null) {
            tvUrl.text = url
            try {
                qrImage.setImageBitmap(QrCodeGenerator.renderBitmap(url, pixelSize = 360))
            } catch (_: Exception) {
                tvUrl.text = "$url（無法產生 QR Code，請直接輸入網址）"
            }
        } else {
            tvUrl.text = "找不到區域網路 IP，請確認 Shield 已連線網路"
        }

        btnClose.requestFocus()
    }

    private fun makeButton(label: String, onClick: () -> Unit): TextView {
        val dp = { v: Int -> (v * context.resources.displayMetrics.density).toInt() }
        return TextView(context).apply {
            text = label
            isFocusable = true
            isClickable = true
            gravity = Gravity.CENTER
            background = ContextCompat.getDrawable(context, R.drawable.bg_pill_button)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(ContextCompat.getColor(context, R.color.text_primary))
            setPadding(dp(11), dp(8), dp(11), dp(8))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                marginEnd = dp(6)
            }
            setOnClickListener { onClick() }
        }
    }
}
