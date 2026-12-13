package kr.codiya.app.callback

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.provider.CallLog
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * 📞 v1.2.9 통화목록: 휴대폰 통화기록(받은 · 부재중 · 건 전화)
 *  · 번호를 누르면 전체 화면 메모 → 고객 스토리에 저장돼서 PC에서도 보여요
 *  · 통화기록은 휴대폰 안에서만 읽어요 (서버로 보내지 않음)
 */
class CallListActivity : Activity() {
    private val GOLD = 0xFF0AA394.toInt()
    private val GOLD2 = 0xFF2CC2B0.toInt()
    private val INK = 0xFF0F181D.toInt()
    private val MUTE = 0xFF5B6870.toInt()
    private val BG = 0xFFF5F7F8.toInt()

    private data class Row(val num: String, val name: String, val type: Int, val date: Long, val dur: Long, var disp: String = "")

    private var all: List<Row> = emptyList()
    private var shown: List<Row> = emptyList()
    private var filter = 0 // 0 전체 · 1 받은 · 2 부재중 · 3 건 전화
    private lateinit var list: ListView
    private lateinit var empty: TextView
    private val chips = ArrayList<TextView>()

    private fun dp(v: Float) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics).toInt()
    private fun round(color: Int, r: Float) = GradientDrawable().apply { setColor(color); cornerRadius = dp(r).toFloat() }
    private fun tv(s: String, size: Float, color: Int, bold: Boolean = false) = TextView(this).apply {
        text = s; setTextSize(TypedValue.COMPLEX_UNIT_SP, size); setTextColor(color)
        if (bold) typeface = Typeface.DEFAULT_BOLD
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Color.WHITE
        if (android.os.Build.VERSION.SDK_INT >= 23) window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(BG) }

        // 머리
        val head = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setBackgroundColor(Color.WHITE)
            setPadding(dp(18f), sysBar("status_bar_height") + dp(18f), dp(18f), dp(12f)) // v1.2.12: 상태표시줄 아래로 띄움
        }
        val top = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        // v1.2.12: 뒤로가기 크게 (누르기 쉽게 동그란 버튼)
        top.addView(tv("‹", 30f, INK, true).apply {
            gravity = Gravity.CENTER; setPadding(0, 0, dp(2f), dp(4f))
            background = round(0xFFEEF2F3.toInt(), 99f); setOnClickListener { finish() }
        }, LinearLayout.LayoutParams(dp(48f), dp(48f)).apply { rightMargin = dp(12f) })
        top.addView(tv("📞 통화목록", 20f, INK, true), LinearLayout.LayoutParams(0, -2, 1f))
        // v1.2.13: ➕ 새 번호 → 코디야 고객으로 추가 (고객 스토리 · 전화 오면 이름·메모가 떠요)
        top.addView(tv("➕ 새 번호", 14f, Color.WHITE, true).apply {
            gravity = Gravity.CENTER
            background = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(GOLD2, GOLD)).apply { cornerRadius = dp(99f).toFloat() }
            setPadding(dp(16f), dp(10f), dp(16f), dp(10f))
            setOnClickListener { addNew() }
        })
        head.addView(top)
        head.addView(tv("번호를 누르면 메모를 남길 수 있어요 · 메모는 고객 스토리에 저장돼 PC에서도 보여요", 13f, MUTE).apply { setLineSpacing(0f, 1.25f) },
            LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4f) })
        val chipRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        listOf("전체", "📞 받은 전화", "📵 부재중", "↗ 건 전화").forEachIndexed { i, s ->
            val ch = tv(s, 13.5f, INK, true).apply {
                setPadding(dp(14f), dp(8f), dp(14f), dp(8f))
                setOnClickListener { filter = i; refresh() }
            }
            chips.add(ch)
            chipRow.addView(ch, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = dp(6f) })
        }
        // v1.2.20 🔍 검색: 이름 · 번호 · 초성(ㅇㅈㅎ) — 한 글자만 넣어도 그 글자가 들어간 건 다 나와요
        val sb = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            background = round(0xFFF1F4F5.toInt(), 14f); setPadding(dp(14f), 0, dp(4f), 0)
        }
        sb.addView(tv("🔍", 15f, MUTE))
        searchEt = android.widget.EditText(this).apply {
            hint = "이름 · 번호 · 초성(예: ㅇㅈㅎ) 검색"; setSingleLine(true); background = null
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f); setPadding(dp(8f), dp(11f), dp(8f), dp(11f))
            imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH
            addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(a: CharSequence?, b: Int, c: Int, d: Int) {}
                override fun onTextChanged(a: CharSequence?, b: Int, c: Int, d: Int) {}
                override fun afterTextChanged(e: android.text.Editable?) { clearBtn.visibility = if (e.isNullOrEmpty()) View.GONE else View.VISIBLE; refresh() }
            })
            setOnEditorActionListener { v, _, _ ->
                (getSystemService(INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager).hideSoftInputFromWindow(v.windowToken, 0); true
            }
        }
        sb.addView(searchEt, LinearLayout.LayoutParams(0, -2, 1f))
        clearBtn = tv("✕", 16f, MUTE, true).apply { setPadding(dp(12f), dp(8f), dp(12f), dp(8f)); visibility = View.GONE; setOnClickListener { searchEt.setText("") } }
        sb.addView(clearBtn)
        head.addView(sb, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12f) })
        head.addView(HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(chipRow) },
            LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12f) })
        root.addView(head)

        empty = tv("", 15f, MUTE).apply { gravity = Gravity.CENTER; setPadding(dp(24f), dp(40f), dp(24f), dp(24f)); setLineSpacing(0f, 1.4f); visibility = View.GONE }
        root.addView(empty, LinearLayout.LayoutParams(-1, -2))
        list = ListView(this).apply {
            divider = null; setPadding(dp(12f), dp(8f), dp(12f), sysBar("navigation_bar_height") + dp(24f)); clipToPadding = false
            adapter = Adapter()
            setOnItemClickListener { _, _, pos, _ ->
                val r = shown.getOrNull(pos) ?: return@setOnItemClickListener
                startActivity(Intent(this@CallListActivity, MemoFullActivity::class.java).putExtra("num", r.num))
            }
        }
        root.addView(list, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
    }

    override fun onResume() {
        super.onResume()
        load()
    }

    /** ➕ 새 번호: 번호 · 이름 · 첫 메모 → 코디야 고객으로 저장 (고객 스토리에 들어가고 PC에서도 보여요) */
    private fun addNew() {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20f), dp(8f), dp(20f), 0) }
        fun et(h: String, type: Int, lines: Int = 1) = android.widget.EditText(this).apply {
            hint = h; inputType = type; setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            if (lines > 1) { minLines = lines; gravity = Gravity.TOP or Gravity.START } else setSingleLine(true)
            box.addView(this, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6f) })
        }
        val numEt = et("전화번호 (예: 010-1234-5678)", android.text.InputType.TYPE_CLASS_PHONE)
        val nameEt = et("이름 (예: 김민수 34평)", android.text.InputType.TYPE_CLASS_TEXT)
        val memoEt = et("첫 메모 (선택)", android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE, 3)
        val dlg = android.app.AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Light_Dialog_Alert).setTitle("➕ 새 번호 저장")
            .setMessage("코디야 고객으로 저장돼요. 이 번호로 전화가 오면 이름 · 메모가 떠요.")
            .setView(box).setNegativeButton("취소", null).setPositiveButton("저장", null).create()
        dlg.setOnShowListener {
            dlg.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val num = CallbackStore.digits(numEt.text.toString())
                val key = CallbackStore.memoKey(num)
                if (key.isEmpty()) { numEt.error = "번호를 정확히 넣어주세요"; return@setOnClickListener }
                val name = nameEt.text.toString().trim()
                val memo = memoEt.text.toString().trim()
                if (name.isEmpty() && memo.isEmpty()) { nameEt.error = "이름이나 메모 중 하나는 넣어주세요"; return@setOnClickListener }
                dlg.dismiss()
                val app = applicationContext
                android.widget.Toast.makeText(app, "저장 중…", android.widget.Toast.LENGTH_SHORT).show()
                Thread {
                    // 번호 전체를 같이 보내서 고객 스토리에 번호가 그대로 저장돼요
                    val j = CallbackStore.memoAdd(app, key, num.replace(Regex("^[*#]\\d{3}"), ""), name.ifEmpty { null }, memo, "note")
                    runOnUiThread {
                        if (j == null) { android.widget.Toast.makeText(app, "저장하지 못했어요. 인터넷을 확인해주세요", android.widget.Toast.LENGTH_SHORT).show(); return@runOnUiThread }
                        android.widget.Toast.makeText(app, "📒 " + (if (name.isNotEmpty()) name else MemoPopup.pretty(num)) + " 저장했어요", android.widget.Toast.LENGTH_SHORT).show()
                        if (!isFinishing) startActivity(Intent(this, MemoFullActivity::class.java).putExtra("num", num))
                    }
                }.start()
            }
        }
        dlg.show()
    }

    private lateinit var searchEt: android.widget.EditText
    private lateinit var clearBtn: TextView
    private val CHO = "ㄱㄲㄴㄷㄸㄹㅁㅂㅃㅅㅆㅇㅈㅉㅊㅋㅌㅍㅎ"
    private fun cho(c: Char): Char = if (c in '가'..'힣') CHO[(c - '가') / 588] else c
    /** 이름 안에 검색어가 이어져 있는지 — 글자 그대로 또는 초성(ㅇㅈㅎ · 오ㅈㅎ 처럼 섞어도) */
    private fun nameHit(name: String, q: String): Boolean {
        val n = name.replace(" ", "")
        if (n.length < q.length) return false
        for (i in 0..n.length - q.length) {
            var ok = true
            for (j in q.indices) {
                val qc = q[j]; val nc = n[i + j]
                if (qc == nc || qc.lowercaseChar() == nc.lowercaseChar()) continue
                if (qc in CHO && cho(nc) == qc) continue
                ok = false; break
            }
            if (ok) return true
        }
        return false
    }
    private fun hit(r: Row, q: String): Boolean {
        val qd = q.filter { it.isDigit() }
        if (qd.isNotEmpty() && qd.length == q.length && r.num.filter { it.isDigit() }.contains(qd)) return true
        return nameHit(r.disp, q)
    }

    private fun sysBar(name: String): Int {
        val id = resources.getIdentifier(name, "dimen", "android")
        return if (id > 0) resources.getDimensionPixelSize(id) else dp(24f)
    }

    private fun allowed() = checkSelfPermission(Manifest.permission.READ_CALL_LOG) == PackageManager.PERMISSION_GRANTED

    private fun load() {
        if (!allowed()) {
            all = emptyList(); refresh()
            empty.text = "통화목록을 보려면 '통화 기록' 권한이 필요해요\n\n👉 여기를 눌러 허용해 주세요"
            empty.setOnClickListener { requestPermissions(arrayOf(Manifest.permission.READ_CALL_LOG), 7790) }
            return
        }
        empty.setOnClickListener(null)
        Thread {
            val out = ArrayList<Row>()
            try {
                contentResolver.query(CallLog.Calls.CONTENT_URI,
                    arrayOf(CallLog.Calls.NUMBER, CallLog.Calls.CACHED_NAME, CallLog.Calls.TYPE, CallLog.Calls.DATE, CallLog.Calls.DURATION),
                    null, null, CallLog.Calls.DATE + " DESC")?.use { cur ->
                    while (cur.moveToNext() && out.size < 1000) { // v1.2.20: 검색용으로 더 많이
                        val num = CallbackStore.digits(cur.getString(0))
                        if (num.length < 8) continue
                        out.add(Row(num, cur.getString(1) ?: "", cur.getInt(2), cur.getLong(3), cur.getLong(4)))
                    }
                }
            } catch (_: Exception) {}
            val names = HashMap<String, String>()
            for (r in out) r.disp = r.name.ifEmpty {
                names.getOrPut(r.num) {
                    CallbackStore.phoneName(this, r.num).ifEmpty { CallbackStore.memoCached(this, CallbackStore.memoKey(r.num))?.optString("name", "") ?: "" }
                }
            }
            runOnUiThread { if (!isFinishing) { all = out; refresh() } }
        }.start()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 7790) load()
    }

    private fun kindOf(t: Int) = when (t) {
        CallLog.Calls.OUTGOING_TYPE -> 3
        CallLog.Calls.MISSED_TYPE, CallLog.Calls.REJECTED_TYPE, CallLog.Calls.BLOCKED_TYPE, CallLog.Calls.VOICEMAIL_TYPE -> 2
        else -> 1
    }

    private fun refresh() {
        chips.forEachIndexed { i, t ->
            t.background = if (i == filter) GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(GOLD2, GOLD)).apply { cornerRadius = dp(99f).toFloat() }
                           else round(0xFFEEF2F3.toInt(), 99f)
            t.setTextColor(if (i == filter) Color.WHITE else 0xFF3B4850.toInt())
        }
        val byKind = if (filter == 0) all else all.filter { kindOf(it.type) == filter }
        val q = if (::searchEt.isInitialized) searchEt.text.toString().replace(" ", "").replace("-", "") else ""
        shown = if (q.isEmpty()) byKind else byKind.filter { hit(it, q) }
        (list.adapter as BaseAdapter).notifyDataSetChanged()
        if (allowed()) {
            empty.text = if (all.isEmpty()) "통화기록이 없어요" else if (::searchEt.isInitialized && searchEt.text.isNotBlank()) "'${searchEt.text.toString().trim()}' 검색 결과가 없어요" else "이 종류의 통화가 없어요"
            empty.visibility = if (shown.isEmpty()) View.VISIBLE else View.GONE
        } else empty.visibility = View.VISIBLE
    }

    private fun whenText(t: Long): String {
        val now = Calendar.getInstance(); val d = Calendar.getInstance().apply { timeInMillis = t }
        val hm = SimpleDateFormat("a h:mm", Locale.KOREA).format(Date(t))
        return when {
            now.get(Calendar.YEAR) == d.get(Calendar.YEAR) && now.get(Calendar.DAY_OF_YEAR) == d.get(Calendar.DAY_OF_YEAR) -> "오늘 $hm"
            now.apply { add(Calendar.DAY_OF_YEAR, -1) }.let { it.get(Calendar.YEAR) == d.get(Calendar.YEAR) && it.get(Calendar.DAY_OF_YEAR) == d.get(Calendar.DAY_OF_YEAR) } -> "어제 $hm"
            else -> SimpleDateFormat("M월 d일 (E) a h:mm", Locale.KOREA).format(Date(t))
        }
    }

    private fun durText(s: Long) = when {
        s <= 0 -> ""
        s < 60 -> "${s}초"
        s < 3600 -> "${s / 60}분 ${s % 60}초"
        else -> "${s / 3600}시간 ${(s % 3600) / 60}분"
    }

    private inner class Adapter : BaseAdapter() {
        override fun getCount() = shown.size
        override fun getItem(p: Int) = shown[p]
        override fun getItemId(p: Int) = p.toLong()
        override fun getView(p: Int, cv: View?, parent: ViewGroup?): View {
            val r = shown[p]
            val k = kindOf(r.type)
            val box = LinearLayout(this@CallListActivity).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                background = round(Color.WHITE, 16f); setPadding(dp(14f), dp(12f), dp(12f), dp(12f))
            }
            val (ico, icoBg) = when (k) { 2 -> "📵" to 0xFFFDECEC.toInt(); 3 -> "↗" to 0xFFE8F0FF.toInt(); else -> "📞" to 0xFFE3F6F2.toInt() }
            box.addView(tv(ico, 17f, if (k == 3) 0xFF3A6FD8.toInt() else INK, true).apply {
                gravity = Gravity.CENTER; background = round(icoBg, 99f)
            }, LinearLayout.LayoutParams(dp(42f), dp(42f)).apply { rightMargin = dp(12f) })
            val mid = LinearLayout(this@CallListActivity).apply { orientation = LinearLayout.VERTICAL }
            val memo = CallbackStore.memoCached(this@CallListActivity, CallbackStore.memoKey(r.num))
            val name = r.disp.ifEmpty { r.name.ifEmpty { CallbackStore.phoneName(this@CallListActivity, r.num) }.ifEmpty { memo?.optString("name", "") ?: "" } }
            mid.addView(tv(if (name.isNotEmpty()) name else MemoPopup.pretty(r.num), 16f, if (k == 2) 0xFFD93025.toInt() else INK, true).apply { maxLines = 1 })
            val sub = (if (name.isNotEmpty()) MemoPopup.pretty(r.num) + " · " else "") + whenText(r.date) +
                (if (k == 2) " · 부재중" else durText(r.dur).let { if (it.isNotEmpty()) " · $it" else "" })
            mid.addView(tv(sub, 12.5f, MUTE).apply { maxLines = 1 }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(2f) })
            box.addView(mid, LinearLayout.LayoutParams(0, -2, 1f))
            val n = memo?.optJSONArray("items")?.length() ?: 0
            box.addView(tv(if (n > 0) "📒 메모 $n" else "✏️ 메모", 12.5f, if (n > 0) GOLD else 0xFF077A6F.toInt(), true).apply {
                background = GradientDrawable().apply { setColor(Color.WHITE); cornerRadius = dp(9f).toFloat(); setStroke(dp(1.2f), GOLD2) }
                setPadding(dp(10f), dp(6f), dp(10f), dp(6f))
            })
            box.background = null; box.setPadding(0, 0, 0, 0)
            // v1.2.14: 아랫줄 [📋 번호 복사] · 전화팝업 ON/OFF · 콜백문자 ON/OFF (끄면 이 번호는 그 창이 안 떠요)
            val ctl = LinearLayout(this@CallListActivity).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            ctl.addView(tv("📋 번호 복사", 12.5f, 0xFF3B4850.toInt(), true).apply {
                background = round(0xFFEEF2F3.toInt(), 99f); setPadding(dp(10f), dp(6f), dp(10f), dp(6f))
                setOnClickListener {
                    val cm = getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager
                    cm.setPrimaryClip(android.content.ClipData.newPlainText("전화번호", MemoPopup.pretty(r.num)))
                    android.widget.Toast.makeText(this@CallListActivity, "📋 " + MemoPopup.pretty(r.num) + " 복사했어요", android.widget.Toast.LENGTH_SHORT).show()
                }
            })
            // v1.2.21 💬 콜백문자 보내기: 누르면 콜백문자 창이 떠서 바로 보낼 수 있어요
            ctl.addView(tv("💬 콜백문자 보내기", 12.5f, Color.WHITE, true).apply {
                background = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(GOLD2, GOLD)).apply { cornerRadius = dp(99f).toFloat() }
                setPadding(dp(12f), dp(6f), dp(12f), dp(6f))
                setOnClickListener {
                    val app = applicationContext
                    android.widget.Toast.makeText(app, "💬 콜백문자 창을 여는 중…", android.widget.Toast.LENGTH_SHORT).show()
                    Thread {
                        val err = CallbackNotifier.manual(app, r.num)
                        if (err != null) runOnUiThread { android.widget.Toast.makeText(app, err, android.widget.Toast.LENGTH_LONG).show() }
                    }.start()
                }
            }, LinearLayout.LayoutParams(-2, -2).apply { leftMargin = dp(8f) })
            // 아랫줄: 이 번호 창 띄우기 ON/OFF
            // v1.2.23: [전화팝업 사용/사용 안함] · [콜백문자 사용/사용 안함] — 이 줄을 눌러도 메모 창은 안 열려요
            val swRow = LinearLayout(this@CallListActivity).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                isClickable = true // 빈 곳을 눌러도 메모 창이 열리지 않게
            }
            fun sw(what: String, kind: String) {
                val box = LinearLayout(this@CallListActivity).apply {
                    orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(10f), 0, dp(2f), 0)
                }
                val on0 = !CallbackStore.blocked(this@CallListActivity, r.num, kind)
                val lab = tv("", 13f, 0xFF3B4850.toInt(), true)
                fun paint(on: Boolean) {
                    lab.text = if (on) "$what 사용" else "$what 사용 안함"
                    lab.setTextColor(if (on) 0xFF077A6F.toInt() else 0xFFD93025.toInt())
                    box.background = round(if (on) 0xFFE3F6F2.toInt() else 0xFFFDECEC.toInt(), 99f)
                }
                val swv = android.widget.Switch(this@CallListActivity).apply {
                    isFocusable = false; scaleX = 0.85f; scaleY = 0.85f
                    isChecked = on0
                    thumbTintList = android.content.res.ColorStateList(arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()), intArrayOf(GOLD, Color.WHITE))
                    trackTintList = android.content.res.ColorStateList(arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()), intArrayOf(0xFF9FDDD4.toInt(), 0xFFE8A0A0.toInt()))
                    setOnCheckedChangeListener { _, on ->
                        paint(on)
                        val app = applicationContext
                        val w2 = if (kind == "cb") "콜백문자가" else "전화팝업이"
                        android.widget.Toast.makeText(app, if (on) "🔔 이 번호도 다시 $w2 떠요" else "🔕 다음부터 이 번호는 $w2 안 떠요", android.widget.Toast.LENGTH_SHORT).show()
                        Thread {
                            val ok = CallbackStore.setBlocked(app, r.num, kind, !on, name)
                            if (!ok) runOnUiThread { android.widget.Toast.makeText(app, "서버에 저장하지 못했어요 (이 휴대폰에는 적용됐어요) · 인터넷이 되면 다시 보내요", android.widget.Toast.LENGTH_SHORT).show() }
                        }.start()
                    }
                }
                paint(on0)
                box.addView(lab)
                box.addView(swv)
                box.setOnClickListener { swv.toggle() } // 글자를 눌러도 켜고 꺼져요
                swRow.addView(box, LinearLayout.LayoutParams(0, -2, 1f).apply { if (kind == "cb") leftMargin = dp(6f) })
            }
            sw("전화팝업", "memo")
            sw("콜백문자", "cb")
            val card = LinearLayout(this@CallListActivity).apply {
                orientation = LinearLayout.VERTICAL
                background = round(Color.WHITE, 16f); setPadding(dp(14f), dp(12f), dp(12f), dp(8f))
                addView(box)
                addView(ctl, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8f) })
                addView(swRow, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4f) })
                setOnClickListener { startActivity(Intent(this@CallListActivity, MemoFullActivity::class.java).putExtra("num", r.num)) }
            }
            return LinearLayout(this@CallListActivity).apply {
                orientation = LinearLayout.VERTICAL; setPadding(0, dp(4f), 0, dp(4f))
                addView(card)
            }
        }
    }
}
