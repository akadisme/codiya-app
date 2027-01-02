package kr.codiya.app.callback

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.json.JSONObject
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * 통화가 끝나면 화면 가운데 뜨는 창: "콜백문자를 보내시겠습니까?"
 * [보내기] → 내용이 채워진 문자앱 열기 / [닫기] → 아무것도 안 보냄
 * ('다른 앱 위에 표시' 권한이 있을 때만, 없으면 알림줄로)
 */
object CallbackPopup {
    private const val GOLD = 0xFF0AA394.toInt()
    private const val GOLD2 = 0xFF2CC2B0.toInt()
    private const val INK = 0xFF0F181D.toInt()
    private const val MUTE = 0xFF5B6870.toInt()
    private var current: View? = null
    private var curParams: WindowManager.LayoutParams? = null

    /** [v1.2.27] 콜백문자 창을 맨 위로 — 전화팝업이 나중에 뜨면 콜백 창을 덮어서 (따로 뜨는 창은 나중에 뜬 게 위로 와요) · 화면 스레드에서 불러요 */
    /** [v1.2.28] 지금 콜백 창이 떠 있나 */
    fun shown() = current != null
    /** [v1.2.28] 전화팝업과 같이 뜨면 화면 아래 절반에 (높이도 아래 절반 안으로) · 혼자면 원래대로 */
    fun fit(c: Context, both: Boolean) {
        val v = current ?: return
        val p = curParams ?: return
        val wm = c.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        if (both) p.y = PopDrag.midY(c)
        v.findViewWithTag<View>("pop_ms")?.requestLayout()
        runCatching { wm.updateViewLayout(v, p) }
        v.post { PopDrag.keepIn(c, v, p) }
    }

    fun raise(c: Context) {
        val v = current ?: return
        val p = curParams ?: return
        val wm = c.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        runCatching { wm.removeView(v); wm.addView(v, p) }
    }
    // 아직 못 띄운 창 (통화 중 대기 전화): first = 창으로 띄우기, second = 알림줄로 보내기
    private val waiting = ArrayDeque<Pair<() -> Unit, () -> Unit>>()
    private val waitNums = ArrayList<String>() // [v1.2.30] 줄 서 있는 번호
    private var curNum = ""

    /** '다른 앱 위에 표시' 허용 여부: 일부 휴대폰(안드로이드 16 등)은 켜 놓아도 false 라서 시스템 기록(AppOps)도 같이 봄 */
    fun canShow(c: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return true
        if (Settings.canDrawOverlays(c)) return true
        return try {
            val ops = c.getSystemService(Context.APP_OPS_SERVICE) as android.app.AppOpsManager
            val mode = if (Build.VERSION.SDK_INT >= 29) ops.unsafeCheckOpNoThrow("android:system_alert_window", android.os.Process.myUid(), c.packageName)
                       else @Suppress("DEPRECATION") ops.checkOpNoThrow("android:system_alert_window", android.os.Process.myUid(), c.packageName)
            mode == android.app.AppOpsManager.MODE_ALLOWED
        } catch (_: Exception) { false }
    }

    /** 백그라운드에서 호출 → 화면에 띄우고 성공 여부 반환 */
    fun show(c: Context, num: String, missed: Boolean, list: List<JSONObject>, hint: Boolean, fallback: () -> Unit = {}): Boolean {
        val latch = CountDownLatch(1)
        var ok = false
        Handler(Looper.getMainLooper()).post {
            ok = try { add(c.applicationContext, num, missed, list, hint, fallback); true } catch (e: Exception) { false }
            latch.countDown()
        }
        latch.await(3, TimeUnit.SECONDS)
        return ok
    }

    private fun dp(c: Context, v: Float) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, c.resources.displayMetrics).toInt()

    private fun round(color: Int, r: Float, c: Context) = GradientDrawable().apply { setColor(color); cornerRadius = dp(c, r).toFloat() }

    private fun add(c: Context, num: String, missed: Boolean, list: List<JSONObject>, hint: Boolean, fallback: () -> Unit) {
        val wm = c.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        // [v1.2.30] 같은 번호 창이 이미 떠 있거나 줄 서 있으면 또 만들지 않음 (닫으면 같은 창이 또 뜨던 것)
        if (current != null && curNum == num) return
        if (waitNums.contains(num)) return
        if (current != null) { // 이미 창이 떠 있으면 닫힌 뒤에 차례로
            waitNums.add(num)
            waiting.addLast(Pair({ waitNums.remove(num); runCatching { add(c, num, missed, list, hint, fallback) }; Unit }, { waitNums.remove(num); fallback() }))
            return
        }
        lateinit var root: View
        root = buildCard(c, num, missed, list, hint, 0, floating = true,
            onClose = { close(wm, root) }, // 닫기 → 다음 번호 창
            onSend = { t, body ->
                // 창이 떠 있는 동안 문자앱 열기 (안드로이드 백그라운드 실행 규칙)
                val i = Intent(c, CallbackSendActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    putExtra("num", num); putExtra("tpl_id", t.optInt("id")); putExtra("text", body)
                    putExtra("kind", if (missed) "missed" else "call")
                    if (t.optBoolean("mms")) putExtra("image", t.optString("image"))
                }
                runCatching { c.startActivity(i) }
                close(wm, root, sending = true) // 보내는 중 → 다음 번호는 문자앱을 가리지 않게 알림줄로
            })
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                   else @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE
        // v1.2.21: 화면을 덮지 않는 떠 있는 창 (전화팝업과 비슷한 크기) · 손잡이로 옮기기·크기 조절 · 마지막 위치·크기 기억
        val w = minOf(c.resources.displayMetrics.widthPixels, dp(c, 460f))
        val params = WindowManager.LayoutParams(
            w, ViewGroup.LayoutParams.WRAP_CONTENT, type,
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL, PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = PopDrag.savedY(c, "cbpop", (PopDrag.realH(c) * 0.5).toInt()) // 처음엔 화면 아래쪽 반 (전화팝업은 위쪽)
        }
        root.findViewWithTag<View>("pop_move")?.setOnTouchListener(PopDrag.moveListener(c, root, params, "cbpop"))
        root.findViewWithTag<View>("pop_size")?.setOnTouchListener(PopDrag.sizeListener(c, root, params, "cbpop_prev",
            { root.findViewWithTag<View>("pop_prev") }, 60f, 0.5f))
        if (MemoPopup.shown()) { PopDrag.split = true; params.y = PopDrag.midY(c) } // [v1.2.29] 전화팝업이 떠 있으면 처음부터 아래 절반에 (떴다가 옮겨지지 않게)
        wm.addView(root, params)
        root.post { PopDrag.keepIn(c, root, params) }
        current = root
        curParams = params
        curNum = num
        PopDrag.arrange(c) // [v1.2.28] 전화팝업과 같이 뜨면 위 · 아래 절반씩
        root.requestFocus()
    }

    /** "콜백문자를 보내시겠습니까?" 창 화면 (화면 위 창 · 알림을 눌렀을 때 화면 둘 다 사용) */
    @SuppressLint("ClickableViewAccessibility")
    fun buildCard(c: Context, num: String, missed: Boolean, list: List<JSONObject>, hint: Boolean, initial: Int,
                  floating: Boolean = false, onClose: () -> Unit, onSend: (JSONObject, String) -> Unit): View {
        var selected = initial.coerceIn(0, list.size - 1)
        val root = object : FrameLayout(c) {
            override fun dispatchKeyEvent(event: KeyEvent): Boolean {
                if (event.keyCode == KeyEvent.KEYCODE_BACK && event.action == KeyEvent.ACTION_UP) { onClose(); return true }
                return super.dispatchKeyEvent(event)
            }
        }
        if (floating) root.setPadding(dp(c, 10f), dp(c, 6f), dp(c, 10f), dp(c, 14f)) // 그림자 자리
        else root.setBackgroundColor(0x99000000.toInt())
        root.isFocusableInTouchMode = true

        val card = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            background = if (floating) GradientDrawable().apply { setColor(Color.WHITE); cornerRadius = dp(c, 22f).toFloat(); setStroke(dp(c, 2f), GOLD2) }
                         else round(Color.WHITE, 24f, c)
            setPadding(dp(c, 20f), dp(c, 20f), dp(c, 20f), dp(c, 16f))
            elevation = dp(c, 12f).toFloat()
            isClickable = true
        }
        fun text(s: String, size: Float, color: Int, bold: Boolean = false) = TextView(c).apply {
            text = s; setTextSize(TypedValue.COMPLEX_UNIT_SP, size); setTextColor(color)
            if (bold) typeface = Typeface.DEFAULT_BOLD
        }
        val lp = { top: Float -> LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(c, top) } }

        if (floating) card.addView(PopDrag.handle(c, "☰  끌어서 위아래로 옮기기").apply { tag = "pop_move" })
        card.addView(text("📨 콜백문자", 13f, GOLD, true))
        card.addView(text("콜백문자를 보내시겠습니까?", 19f, INK, true), lp(4f))
        val masked = CallbackStore.mask(num)
        card.addView(text(if (missed) "📵 부재중 전화 · $masked" else "📞 통화 종료 · $masked", 14.5f, MUTE), lp(4f))
        if (hint) {
            card.addView(text("🎯 ${list[0].optString("title")} 홈페이지에서 온 전화예요", 13.5f, 0xFF1D7D5C.toInt(), true).apply {
                background = round(0xFFE3F6EE.toInt(), 10f, c); setPadding(dp(c, 10f), dp(c, 6f), dp(c, 10f), dp(c, 6f))
            }, lp(10f))
        }

        // 미리보기
        val preview = text("", 14f, 0xFF2B2B2B.toInt()).apply { setLineSpacing(0f, 1.25f) }
        fun body(i: Int) = if (missed) list[i].optString("text_missed") else list[i].optString("text")
        val mmsTag = text("📷 사진도 같이 보내요", 12.5f, 0xFF3A86D8.toInt(), true)

        // 현장 고르기 (2개 이상일 때)
        val chips = ArrayList<TextView>()
        fun paint() {
            chips.forEachIndexed { i, t ->
                t.background = if (i == selected) GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(GOLD2, GOLD)).apply { cornerRadius = dp(c, 99f).toFloat() }
                               else round(0xFFEEF2F3.toInt(), 99f, c)
                t.setTextColor(if (i == selected) Color.WHITE else 0xFF3B4850.toInt())
            }
            preview.text = body(selected)
            mmsTag.visibility = if (list[selected].optBoolean("mms")) View.VISIBLE else View.GONE
        }
        if (list.size > 1) {
            card.addView(text("어느 현장 문의였나요?", 13.5f, MUTE, true), lp(14f))
            val row = LinearLayout(c).apply { orientation = LinearLayout.HORIZONTAL }
            list.forEachIndexed { i, t ->
                val chip = text(t.optString("title"), 14f, INK, true).apply {
                    setPadding(dp(c, 14f), dp(c, 8f), dp(c, 14f), dp(c, 8f))
                    maxLines = 1; ellipsize = TextUtils.TruncateAt.END; maxWidth = dp(c, 160f)
                    setOnClickListener { selected = i; paint() }
                }
                chips.add(chip)
                row.addView(chip, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { rightMargin = dp(c, 6f) })
            }
            card.addView(HorizontalScrollView(c).apply { isHorizontalScrollBarEnabled = false; addView(row) }, lp(6f))
        }
        val scroll = ScrollView(c).apply {
            background = round(0xFFEEF0F3.toInt(), 16f, c)
            setPadding(dp(c, 14f), dp(c, 12f), dp(c, 14f), dp(c, 12f))
            addView(preview)
        }
        // 떠 있는 창: 처음엔 전화팝업 아래 칸과 비슷한 높이 · 끌어서 바꾼 높이는 기억
        val maxH = (c.resources.displayMetrics.heightPixels * (if (floating) 0.22 else 0.36)).toInt()
        val savedPrev = if (floating) PopDrag.savedH(c, "cbpop_prev") else -1
        if (floating) scroll.tag = "pop_prev"
        card.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
            if (savedPrev > 0) savedPrev else ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(c, 12f) })
        if (savedPrev <= 0) scroll.viewTreeObserver.addOnGlobalLayoutListener {
            if (scroll.layoutParams.height == ViewGroup.LayoutParams.WRAP_CONTENT && scroll.height > maxH)
                scroll.layoutParams = (scroll.layoutParams as LinearLayout.LayoutParams).apply { height = maxH }
        }

        card.addView(mmsTag, lp(8f))

        // 버튼
        val btns = LinearLayout(c).apply { orientation = LinearLayout.HORIZONTAL }
        val close = text("닫기", 16f, 0xFF3B4850.toInt(), true).apply {
            gravity = Gravity.CENTER; background = round(0xFFEEF2F3.toInt(), 14f, c)
            setPadding(0, dp(c, 14f), 0, dp(c, 14f))
            setOnClickListener { onClose() }
        }
        val send = text("💬 보내기", 16f, Color.WHITE, true).apply {
            gravity = Gravity.CENTER
            background = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(GOLD2, GOLD)).apply { cornerRadius = dp(c, 14f).toFloat() }
            setPadding(0, dp(c, 14f), 0, dp(c, 14f))
            setOnClickListener { onSend(list[selected], body(selected)) }
        }
        btns.addView(close, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = dp(c, 8f) })
        btns.addView(send, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.6f))
        card.addView(btns, lp(16f))
        card.addView(text("문자앱이 열리면 전송 버튼을 한 번 더 눌러주세요", 12f, MUTE).apply { gravity = Gravity.CENTER }, lp(10f))
        if (floating) card.addView(PopDrag.handle(c, "━━━  끌어서 크기 조절  ━━━").apply { tag = "pop_size"; setPadding(0, dp(c, 10f), 0, 0) })

        // v1.2.26: 가로 화면에서도 버튼이 잘리지 않게 — 버튼 위 내용(제목 · 현장 · 미리보기)만 넘치면 스크롤
        run {
            val start = if (floating) 1 else 0
            val end = card.indexOfChild(btns)
            if (end > start) {
                val mid = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL }
                val moving = (start until end).map { card.getChildAt(it) }
                moving.forEach { v -> val vlp = v.layoutParams; card.removeView(v); mid.addView(v, vlp) }
                val reserve = dp(c, if (floating) 190f else 150f) // 버튼 · 안내 글 · 손잡이 · 여백
                val ms = MaxScroll(c) {
                    val avail = if (floating) PopDrag.bottomLimit(c) - (if (PopDrag.split) PopDrag.midY(c) else PopDrag.topLimit(c)) else c.resources.displayMetrics.heightPixels - dp(c, 40f) // [v1.2.28] 전화팝업과 같이 뜨면 아래 절반만
                    (avail - reserve).coerceAtLeast(dp(c, 90f))
                }
                ms.addView(mid)
                ms.tag = "pop_ms"
                card.addView(ms, start, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
                scroll.isNestedScrollingEnabled = true
            }
        }

        if (floating) {
            card.setPadding(dp(c, 18f), dp(c, 8f), dp(c, 18f), dp(c, 10f))
            root.addView(card, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        } else {
            val w = minOf(c.resources.displayMetrics.widthPixels - dp(c, 32f), dp(c, 440f))
            root.addView(card, FrameLayout.LayoutParams(w, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
            root.setOnTouchListener { _, _ -> true } // 바깥을 눌러도 닫히지 않게 (실수 방지)
        }
        paint()
        return root
    }

    /** 권한 안내 창: "다른 앱 위에 표시"를 켜면 다음부터 통화 후 바로 창이 떠요 */
    fun buildGuide(c: Context, onLater: () -> Unit, onOk: () -> Unit): View {
        val root = FrameLayout(c).apply { setBackgroundColor(0x99000000.toInt()) }
        val card = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            background = round(Color.WHITE, 24f, c)
            setPadding(dp(c, 22f), dp(c, 22f), dp(c, 22f), dp(c, 18f))
        }
        fun tv(s: String, size: Float, color: Int, bold: Boolean = false) = TextView(c).apply {
            text = s; setTextSize(TypedValue.COMPLEX_UNIT_SP, size); setTextColor(color); setLineSpacing(0f, 1.3f)
            if (bold) typeface = Typeface.DEFAULT_BOLD
        }
        val lp = { top: Float -> LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(c, top) } }
        card.addView(tv("📨 콜백문자", 13f, GOLD, true))
        card.addView(tv("콜백문자를 사용하시려면\n'다른 앱 위에 표시'를 켜주세요", 18f, INK, true), lp(6f))
        card.addView(tv("다음 화면에서 [코디야]를 찾아 켜고 뒤로 가기를 누르면 바로 보내기 창이 나와요.", 14.5f, MUTE), lp(10f))
        val btns = LinearLayout(c).apply { orientation = LinearLayout.HORIZONTAL }
        val later = tv("나중에", 16f, 0xFF3B4850.toInt(), true).apply {
            gravity = Gravity.CENTER; background = round(0xFFEEF2F3.toInt(), 14f, c)
            setPadding(0, dp(c, 14f), 0, dp(c, 14f)); setOnClickListener { onLater() }
        }
        val ok = tv("확인", 16f, Color.WHITE, true).apply {
            gravity = Gravity.CENTER
            background = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(0xFF37C495.toInt(), 0xFF21A67A.toInt())).apply { cornerRadius = dp(c, 14f).toFloat() }
            setPadding(0, dp(c, 14f), 0, dp(c, 14f)); setOnClickListener { onOk() }
        }
        btns.addView(later, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = dp(c, 8f) })
        btns.addView(ok, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.6f))
        card.addView(btns, lp(18f))
        val w = minOf(c.resources.displayMetrics.widthPixels - dp(c, 32f), dp(c, 440f))
        root.addView(card, FrameLayout.LayoutParams(w, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        return root
    }

    private fun close(wm: WindowManager, v: View, sending: Boolean = false) {
        runCatching { wm.removeView(v) }
        if (current === v) {
            current = null
            curParams = null
            curNum = ""
            PopDrag.arrange(v.context.applicationContext) // [v1.2.28] 전화팝업만 남으면 다시 원래 크기로
            if (sending) {
                while (waiting.isNotEmpty()) { val f = waiting.removeFirst().second; Thread { runCatching { f() } }.start() }
            } else {
                waiting.removeFirstOrNull()?.let { next -> Handler(Looper.getMainLooper()).postDelayed({ next.first() }, 350) }
            }
        }
    }
}
