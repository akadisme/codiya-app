package kr.codiya.app.callback

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Typeface
import android.util.DisplayMetrics
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.TextView

/**
 * v1.2.21 전화팝업 · 콜백문자 창: 손잡이로 옮기기 · 크기 조절 · 마지막 위치·크기 기억 (창마다 따로)
 *  · 옮기기: 창 맨 위 "☰ 끌어서 위아래로 옮기기"
 *  · 크기: 창 맨 아래 "━━ 끌어서 크기 조절 ━━" → 안쪽 내용 칸(지난 메모 · 문자 내용)이 늘고 줄어요
 *    창은 내용에 맞춰 같이 늘고 줄어서 버튼이 항상 함께 따라와요
 */
object PopDrag {
    private fun dp(c: Context, v: Float) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, c.resources.displayMetrics).toInt()

    fun handle(c: Context, label: String) = TextView(c).apply {
        text = label; setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f); setTextColor(0xFF7A8A90.toInt())
        typeface = Typeface.DEFAULT_BOLD; gravity = Gravity.CENTER
        setPadding(0, dp(c, 4f), 0, dp(c, 8f))
    }

    /** 휴대폰 화면 전체 높이 (상태표시줄 · 아래 버튼줄 포함) */
    fun realH(c: Context): Int {
        val m = DisplayMetrics()
        @Suppress("DEPRECATION") (c.getSystemService(Context.WINDOW_SERVICE) as WindowManager).defaultDisplay.getRealMetrics(m)
        return m.heightPixels
    }
    private fun bar(c: Context, name: String, def: Float): Int {
        val id = c.resources.getIdentifier(name, "dimen", "android")
        return if (id > 0) c.resources.getDimensionPixelSize(id) else dp(c, def)
    }
    /** [v1.2.28] 전화팝업 · 콜백문자 창이 같이 떠 있으면 true → 안 겹치게 전화팝업은 위 절반, 콜백문자는 아래 절반 (누가 먼저 떴든) */
    @Volatile var split = false
    fun midY(c: Context) = topLimit(c) + (bottomLimit(c) - topLimit(c)) / 2
    /** 창이 하나 뜨거나 닫힐 때마다 불러요 (화면 스레드) */
    fun arrange(c: Context) {
        val both = MemoPopup.shown() && CallbackPopup.shown()
        split = both
        MemoPopup.fit(c, both)
        CallbackPopup.fit(c, both)
    }
    fun topLimit(c: Context) = bar(c, "status_bar_height", 24f) + dp(c, 4f)
    fun bottomLimit(c: Context) = realH(c) - bar(c, "navigation_bar_height", 48f) - dp(c, 4f)

    fun savedY(c: Context, key: String, def: Int): Int {
        val p = CallbackStore.prefs(c)
        return if (p.contains("${key}_y")) (p.getFloat("${key}_y", 0f) * realH(c)).toInt() else def
    }
    /** 저장된 안쪽 칸 높이 (없으면 -1) */
    fun savedH(c: Context, key: String): Int {
        val p = CallbackStore.prefs(c)
        return if (p.contains("${key}_h")) (p.getFloat("${key}_h", 0f) * realH(c)).toInt() else -1
    }

    /** 창이 화면 밖으로 나가지 않게 */
    fun keepIn(c: Context, root: View, p: WindowManager.LayoutParams) {
        val wm = c.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val maxY = (bottomLimit(c) - root.height).coerceAtLeast(topLimit(c))
        val ny = p.y.coerceIn(topLimit(c), maxY)
        if (ny != p.y) { p.y = ny; runCatching { wm.updateViewLayout(root, p) } }
    }

    @SuppressLint("ClickableViewAccessibility")
    fun moveListener(c: Context, root: View, p: WindowManager.LayoutParams, key: String): View.OnTouchListener {
        val wm = c.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        var downY = 0f; var startY = 0
        return View.OnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { downY = e.rawY; startY = p.y }
                MotionEvent.ACTION_MOVE -> {
                    val maxY = (bottomLimit(c) - root.height).coerceAtLeast(topLimit(c))
                    p.y = (startY + (e.rawY - downY)).toInt().coerceIn(topLimit(c), maxY)
                    runCatching { wm.updateViewLayout(root, p) }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL ->
                    CallbackStore.prefs(c).edit().putFloat("${key}_y", p.y.toFloat() / realH(c)).apply()
            }
            true
        }
    }

    /** target(안쪽 칸) 높이를 끌어서 바꾸기 → 창도 같이 늘고 줄어요 */
    @SuppressLint("ClickableViewAccessibility")
    fun sizeListener(c: Context, root: View, p: WindowManager.LayoutParams, key: String, target: () -> View?, minDp: Float, maxFrac: Float): View.OnTouchListener {
        var downY = 0f; var startH = 0
        return View.OnTouchListener { _, e ->
            val t = target() ?: return@OnTouchListener true
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { downY = e.rawY; startH = t.height }
                MotionEvent.ACTION_MOVE -> {
                    val nh = (startH + (e.rawY - downY)).toInt().coerceIn(dp(c, minDp), (realH(c) * maxFrac).toInt())
                    t.layoutParams = t.layoutParams.apply { height = nh }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    CallbackStore.prefs(c).edit().putFloat("${key}_h", t.height.toFloat() / realH(c)).apply()
                    root.post { keepIn(c, root, p) }
                }
            }
            true
        }
    }
}

/** v1.2.26: 가로 화면처럼 높이가 낮을 때 넘치는 부분만 스크롤 (버튼 글자가 잘리지 않게) · 높이가 넉넉하면 보통 화면 그대로 */
class MaxScroll(c: android.content.Context, private val maxPx: () -> Int) : android.widget.ScrollView(c) {
    init { isVerticalScrollBarEnabled = true; isFillViewport = false }
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, android.view.View.MeasureSpec.makeMeasureSpec(maxPx().coerceAtLeast(1), android.view.View.MeasureSpec.AT_MOST))
    }
}
