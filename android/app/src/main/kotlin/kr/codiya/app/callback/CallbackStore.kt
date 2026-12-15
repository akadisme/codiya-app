package kr.codiya.app.callback

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 콜백문자 저장소: 기기 토큰, 서버 설정(캐시), 통화 상태, 오늘 보낸 번호, 보낼 기록 */
object CallbackStore {
    private const val PREFS = "gr_callback"

    fun prefs(c: Context): SharedPreferences = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    // 👤 휴대폰 연락처에 저장된 이름 (그 번호만 찾아봄 · 찾은 이름은 잠깐 기억)
    private val pnCache = java.util.concurrent.ConcurrentHashMap<String, String>()
    fun phoneName(c: Context, num: String): String {
        val d = digits(num).filter { it.isDigit() }
        if (d.length < 8) return ""
        pnCache[d]?.let { return it }
        if (c.checkSelfPermission(android.Manifest.permission.READ_CONTACTS) != android.content.pm.PackageManager.PERMISSION_GRANTED) return ""
        val n = try {
            c.contentResolver.query(android.net.Uri.withAppendedPath(android.provider.ContactsContract.PhoneLookup.CONTENT_FILTER_URI, android.net.Uri.encode(d)),
                arrayOf(android.provider.ContactsContract.PhoneLookup.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) (it.getString(0) ?: "").trim() else "" } ?: ""
        } catch (e: Exception) { "" }
        if (n.isNotEmpty()) pnCache[d] = n
        return n
    }
    /** 화면에 보일 이름: 휴대폰에 저장된 이름 → 코디야 연락처 이름 → 없음("") */
    fun dispName(c: Context, num: String, d: JSONObject?): String =
        phoneName(c, num).ifEmpty { d?.optString("name", "") ?: "" }

    fun setDevice(c: Context, token: String, apiBase: String) {
        prefs(c).edit().putString("token", token).putString("api", apiBase).apply()
    }

    /** 번호 정리: 숫자만 + 투넘버 앞자리(*281 등)는 그대로 (온 번호 그대로 답장) */
    fun digits(n: String?): String {
        val raw = (n ?: "").filter { it.isDigit() || it == '*' || it == '#' }
        if (raw.isEmpty()) return raw
        val head = raw.takeWhile { it == '*' || it == '#' }
        val rest = raw.drop(head.length).filter { it.isDigit() }
        if (head.isNotEmpty()) return head + rest
        return if (rest.startsWith("82") && rest.length >= 11) "0" + rest.substring(2) else rest
    }

    /** 코디야: 번호를 가리지 않고 보기 좋게 (010-1234-5678 / 투넘버 *281-010-1234-5678) */
    fun mask(d: String): String {
        val m = Regex("^([*#]\\d{3})(\\d{7,})$").find(d)
        if (m != null) return m.groupValues[1] + "-" + mask(m.groupValues[2])
        val n = d.filter { it.isDigit() }
        if (n.length < 7) return "***"
        Regex("^(01[0-9])([0-9]{3,4})([0-9]{4})$").find(n)?.let { return it.groupValues[1] + "-" + it.groupValues[2] + "-" + it.groupValues[3] }
        Regex("^(02)([0-9]{3,4})([0-9]{4})$").find(n)?.let { return it.groupValues[1] + "-" + it.groupValues[2] + "-" + it.groupValues[3] }
        Regex("^(0[3-9][0-9])([0-9]{3,4})([0-9]{4})$").find(n)?.let { return it.groupValues[1] + "-" + it.groupValues[2] + "-" + it.groupValues[3] }
        Regex("^(1[5-9][0-9]{2})([0-9]{4})$").find(n)?.let { return it.groupValues[1] + "-" + it.groupValues[2] }
        return n
    }

    fun hash(d: String): String {
        val md = MessageDigest.getInstance("SHA-1").digest("grcb|$d".toByteArray())
        return md.joinToString("") { "%02x".format(it) }
    }

    /** 최근 통화 감지 결과 (설정 화면에 표시 → 창이 안 뜬 이유 확인용) */
    fun diag(c: Context, msg: String) {
        val t = SimpleDateFormat("MM/dd HH:mm", Locale.KOREA).format(Date())
        val old = prefs(c).getString("diag", "") ?: ""
        val lines = ("$t  $msg\n" + old).lines().filter { it.isNotBlank() }.take(20)
        prefs(c).edit().putString("diag", lines.joinToString("\n")).apply()
        val app = c.applicationContext
        Thread { uploadDiag(app) }.start()
    }

    /** 휴대폰 상태 한 줄 (권한·배터리·데이터 절약) — PC에서 같이 보이게 */
    fun phoneState(c: Context): String {
        val ver = runCatching { c.packageManager.getPackageInfo(c.packageName, 0).versionName }.getOrNull() ?: "?"
        val pm = c.getSystemService(Context.POWER_SERVICE) as android.os.PowerManager
        val batt = if (android.os.Build.VERSION.SDK_INT >= 23) pm.isIgnoringBatteryOptimizations(c.packageName) else true
        val cm = c.getSystemService(Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager
        val saver = android.os.Build.VERSION.SDK_INT >= 24 && cm.restrictBackgroundStatus == android.net.ConnectivityManager.RESTRICT_BACKGROUND_STATUS_ENABLED
        fun ok(p: String) = c.checkSelfPermission(p) == android.content.pm.PackageManager.PERMISSION_GRANTED
        val overlay = android.os.Build.VERSION.SDK_INT < 23 || android.provider.Settings.canDrawOverlays(c)
        var role = false
        if (android.os.Build.VERSION.SDK_INT >= 29) {
            val rm = c.getSystemService(android.app.role.RoleManager::class.java)
            role = rm != null && rm.isRoleHeld(android.app.role.RoleManager.ROLE_CALL_SCREENING)
        }
        fun yn(b: Boolean) = if (b) "O" else "X"
        return "앱 $ver · 안드로이드 ${android.os.Build.VERSION.RELEASE} · ${android.os.Build.MODEL}\n" +
            "번호확인 ${yn(role)} · 전화권한 ${yn(ok(android.Manifest.permission.READ_PHONE_STATE))} · 통화기록 ${yn(ok(android.Manifest.permission.READ_CALL_LOG))} · " +
            "확인창 ${yn(overlay)} · 요약저장 ${yn(SummaryListener.enabled(c))} · 전화받기 ${yn(android.os.Build.VERSION.SDK_INT < 26 || ok(android.Manifest.permission.ANSWER_PHONE_CALLS))} · 배터리 제한없음 ${yn(batt)} · 데이터절약 ${if (saver) "켜짐(막힘)" else "꺼짐"}"
    }

    /** 기록을 서버로 (PC 홈페이지에서 보고 복사) — 백그라운드에서, 실패하면 다음에 */
    @Synchronized
    fun uploadDiag(c: Context) {
        val p = prefs(c)
        val token = p.getString("token", null) ?: return
        val text = phoneState(c) + "\n\n" + (p.getString("diag", "") ?: "")
        if (text == p.getString("diag_sent", "")) return
        try {
            val con = (URL(api(c) + "/v1/callback/diag").openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"; doOutput = true; connectTimeout = 6000; readTimeout = 9000
                setRequestProperty("Content-Type", "application/json")
            }
            con.outputStream.use { it.write(JSONObject().put("token", token).put("text", text).toString().toByteArray()) }
            if (con.responseCode in 200..299) p.edit().putString("diag_sent", text).apply()
            con.disconnect()
        } catch (_: Exception) {
        }
    }

    // ---------- 전화 메모 ----------
    /** 메모용 고객 키: 투넘버 앞자리(*281)는 빼고 실제 번호로 (서버 gr_cb_memo_key 와 같은 방식) */
    fun memoKey(num: String): String {
        val d = num.replace(Regex("^[*#]\\d{3}"), "").filter { it.isDigit() }
        if (d.length < 8) return ""
        val md = MessageDigest.getInstance("SHA-1").digest("grmemo|$d".toByteArray())
        return md.joinToString("") { "%02x".format(it) }
    }

    fun api(c: Context): String = prefs(c).getString("api", "https://api.codiya.kr") ?: "https://api.codiya.kr"

    /**
     * 메모 불러오기 — 백그라운드에서. 절대 null 아님:
     *  성공 → 서버 내용 / 실패 → 저장해둔 것, 없으면 빈 메모 + "_err"(이유) — 화면이 '불러오는 중'에 멈추지 않게
     */
    fun memoGet(c: Context, key: String, mask: String, call: Boolean, num: String = ""): JSONObject {
        fun fail(why: String): JSONObject {
            diag(c, "메모 불러오기 실패 · $why")
            return (memoCached(c, key) ?: JSONObject().put("ok", true).put("name", "").put("calls", 0).put("items", org.json.JSONArray()))
                .put("_err", why)
        }
        val token = prefs(c).getString("token", null) ?: return fail("앱 로그인 정보 없음 (앱을 한 번 열어주세요)")
        var lastWhy = ""
        for (attempt in 1..2) { // 한 번 더 시도
            try {
                val url = URL(api(c) + "/v1/memo?token=" + URLEncoder.encode(token, "UTF-8") + "&hash=" + key +
                    "&mask=" + URLEncoder.encode(mask, "UTF-8") + "&call=" + (if (call && attempt == 1) 1 else 0) +
                    // 👤 PC 전화팝업에도 휴대폰에 저장된 이름이 먼저 보이게 (울릴 때만 · 서버엔 1시간만 두고 지움)
                    (if (call && attempt == 1 && num.isNotEmpty()) phoneName(c, num).let { if (it.isNotEmpty()) "&pname=" + URLEncoder.encode(it, "UTF-8") else "" } else "") +
                    // 🖥 PC 전화팝업: 울릴 때 번호를 같이 보내서 PC에 띄움 (서버엔 1시간만 두고 지움)
                    (if (call && attempt == 1 && num.isNotEmpty()) "&num=" + URLEncoder.encode(num, "UTF-8") else ""))
                val con = (url.openConnection() as HttpURLConnection).apply { connectTimeout = 6000; readTimeout = 9000 }
                val code = con.responseCode
                val body = (if (code in 200..299) con.inputStream else con.errorStream)?.bufferedReader()?.readText() ?: ""
                con.disconnect()
                val j = runCatching { JSONObject(body) }.getOrNull()
                if (j == null) { lastWhy = "서버 응답 $code"; continue }
                if (j.optBoolean("off")) return j
                if (!j.optBoolean("ok")) { lastWhy = "서버 $code " + j.optString("error"); if (code in 400..499) break else continue }
                prefs(c).edit().putString("memo_$key", body).apply()
                Card.sync(c, key, j) // 📇 명함이 있으면 받아두기
                return j
            } catch (e: Exception) {
                lastWhy = "인터넷 연결 (" + (e.javaClass.simpleName) + ")"
            }
        }
        return fail(lastWhy)
    }

    // ---------- 🔕 이 번호 사용 안함 (v1.2.9) ----------
    // kind: "memo" = 전화팝업(휴대폰·PC) · "cb" = 콜백문자 — 받기 전 알림은 그대로 와요
    // 코디야 서버에 저장 → 고객 스토리 '사용 안함 번호' 탭에서 다시 켤 수 있어요 (휴대폰엔 목록을 기억해 둠)
    fun blocked(c: Context, num: String, kind: String): Boolean {
        val k = memoKey(num)
        if (k.isEmpty()) return false
        return (prefs(c).getStringSet("blk_$kind", emptySet()) ?: emptySet()).contains(k)
    }

    /** v1.2.22: 켜고 끄기는 📞 통화목록에서만 · 휴대폰 값이 우선 (서버는 PC 전화팝업 · 새 휴대폰 복원용으로만 저장) */
    fun setBlocked(c: Context, num: String, kind: String, on: Boolean, name: String = ""): Boolean {
        val k = memoKey(num)
        if (k.isEmpty()) return false
        synchronized(this) {
            val p = prefs(c)
            val set = HashSet(p.getStringSet("blk_$kind", emptySet()) ?: emptySet())
            if (on) set.add(k) else set.remove(k)
            p.edit().putStringSet("blk_$kind", set).putBoolean("blk_local", true).apply()
        }
        val ok = postBlock(c, k, kind, on, digits(num), name.ifEmpty { phoneName(c, num) })
        if (!ok) synchronized(this) { // 못 보냈으면 다음에 다시 보내기
            val p = prefs(c)
            val q = try { org.json.JSONArray(p.getString("blk_pend", "[]")) } catch (_: Exception) { org.json.JSONArray() }
            q.put(JSONObject().put("hash", k).put("kind", kind).put("on", on).put("num", digits(num)).put("name", name))
            p.edit().putString("blk_pend", q.toString()).apply()
        }
        return ok
    }

    private fun postBlock(c: Context, k: String, kind: String, on: Boolean, num: String, name: String): Boolean {
        val token = prefs(c).getString("token", null) ?: return false
        return try {
            val con = (URL(api(c) + "/v1/block/set").openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"; doOutput = true; connectTimeout = 5000; readTimeout = 10000
                setRequestProperty("Content-Type", "application/json")
            }
            val o = JSONObject().put("token", token).put("hash", k).put("kind", kind).put("on", on).put("num", num).put("name", name)
            con.outputStream.use { it.write(o.toString().toByteArray()) }
            val res = (if (con.responseCode in 200..299) con.inputStream else con.errorStream)?.bufferedReader()?.readText() ?: ""
            con.disconnect()
            JSONObject(res).optBoolean("ok")
        } catch (_: Exception) { false }
    }

    /** 서버 목록은 이 휴대폰에서 아직 한 번도 안 바꿨을 때(새 휴대폰)만 가져오고, 못 보낸 변경은 다시 보내기 */
    private fun syncBlocked(c: Context, j: JSONObject) {
        val p = prefs(c)
        val pend = p.getString("blk_pend", "[]") ?: "[]"
        if (pend != "[]") {
            val q = try { org.json.JSONArray(pend) } catch (_: Exception) { org.json.JSONArray() }
            val left = org.json.JSONArray()
            for (i in 0 until q.length()) {
                val o = q.optJSONObject(i) ?: continue
                if (!postBlock(c, o.optString("hash"), o.optString("kind"), o.optBoolean("on"), o.optString("num"), o.optString("name"))) left.put(o)
            }
            p.edit().putString("blk_pend", left.toString()).apply()
        }
        if (p.getBoolean("blk_local", false)) return
        val b = j.optJSONObject("block") ?: return
        val e = p.edit()
        for (kind in arrayOf("memo", "cb")) {
            val a = b.optJSONArray(kind) ?: continue
            e.putStringSet("blk_$kind", (0 until a.length()).map { a.optString(it) }.filter { it.isNotEmpty() }.toHashSet())
        }
        e.putBoolean("blk_local", true).apply()
    }

    fun memoCached(c: Context, key: String): JSONObject? =
        prefs(c).getString("memo_$key", null)?.let { runCatching { JSONObject(it) }.getOrNull() }

    /** 메모 저장 (name 이 null 이면 이름은 그대로) → 새 메모 묶음 또는 null — 백그라운드에서 */
    fun memoAdd(c: Context, key: String, mask: String, name: String?, body: String, kind: String): JSONObject? {
        val token = prefs(c).getString("token", null) ?: return null
        return try {
            val con = (URL(api(c) + "/v1/memo/add").openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"; doOutput = true; connectTimeout = 5000; readTimeout = 25000
                setRequestProperty("Content-Type", "application/json")
            }
            val o = JSONObject().put("token", token).put("hash", key).put("mask", mask).put("body", body).put("kind", kind)
            if (name != null) o.put("name", name)
            con.outputStream.use { it.write(o.toString().toByteArray()) }
            val res = (if (con.responseCode in 200..299) con.inputStream else con.errorStream)?.bufferedReader()?.readText() ?: ""
            con.disconnect()
            val j = JSONObject(res)
            if (j.optBoolean("ok")) { prefs(c).edit().putString("memo_$key", res).apply(); j } else null
        } catch (_: Exception) {
            null
        }
    }

    /** 지난 메모 고치기(edit) · 지우기(del) → 바뀐 메모 목록 */
    fun memoChange(c: Context, key: String, id: Int, body: String?): JSONObject? {
        val token = prefs(c).getString("token", null) ?: return null
        return try {
            val con = (URL(api(c) + (if (body == null) "/v1/memo/del" else "/v1/memo/edit")).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"; doOutput = true; connectTimeout = 5000; readTimeout = 12000
                setRequestProperty("Content-Type", "application/json")
            }
            val o = JSONObject().put("token", token).put("hash", key).put("id", id)
            if (body != null) o.put("body", body)
            con.outputStream.use { it.write(o.toString().toByteArray()) }
            val res = (if (con.responseCode in 200..299) con.inputStream else con.errorStream)?.bufferedReader()?.readText() ?: ""
            con.disconnect()
            val j = JSONObject(res)
            if (j.optBoolean("ok") && j.has("items")) { prefs(c).edit().putString("memo_$key", res).apply(); j } else null
        } catch (_: Exception) {
            null
        }
    }

    /** 최근 걸려온 번호 (에이닷 요약 공유할 때 고르기용, 휴대폰 안에만 저장) */
    @Synchronized
    fun addRecent(c: Context, num: String, name: String = "") {
        val p = prefs(c)
        val arr = runCatching { org.json.JSONArray(p.getString("recent", "[]")) }.getOrDefault(org.json.JSONArray())
        val out = org.json.JSONArray().put(JSONObject().put("n", num).put("t", System.currentTimeMillis()).put("name", name))
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            if (o.optString("n") != num && out.length() < 30) out.put(o)
        }
        p.edit().putString("recent", out.toString()).apply()
    }

    fun recent(c: Context): List<JSONObject> {
        val arr = runCatching { org.json.JSONArray(prefs(c).getString("recent", "[]")) }.getOrDefault(org.json.JSONArray())
        return (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }
    }

    // ---------- 이번 통화 동안 걸려온 번호들 (통화 중 대기 전화 포함) ----------
    @Synchronized
    fun addCallNum(c: Context, num: String) {
        val p = prefs(c)
        val now = System.currentTimeMillis()
        val arr = runCatching { org.json.JSONArray(p.getString("call_nums", "[]")) }.getOrDefault(org.json.JSONArray())
        val out = org.json.JSONArray()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            if (o.optString("n") != num && now - o.optLong("t") < 3 * 60 * 60 * 1000L) out.put(o)
        }
        out.put(JSONObject().put("n", num).put("t", now))
        p.edit().putString("call_nums", out.toString()).apply()
    }

    /** 이번 통화 묶음의 번호들을 꺼내고 비움 (최근 3시간 안, 걸려온 순서대로) */
    @Synchronized
    fun takeCallNums(c: Context): List<String> {
        val p = prefs(c)
        val now = System.currentTimeMillis()
        val arr = runCatching { org.json.JSONArray(p.getString("call_nums", "[]")) }.getOrDefault(org.json.JSONArray())
        p.edit().putString("call_nums", "[]").apply()
        return (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }
            .filter { now - it.optLong("t") < 3 * 60 * 60 * 1000L }
            .sortedBy { it.optLong("t") }.map { it.optString("n") }.filter { it.isNotEmpty() }
    }

    fun today(): String = SimpleDateFormat("yyyy-MM-dd", Locale.KOREA).format(Date())

    // ---------- 서버 설정 ----------
    fun cachedConfig(c: Context): JSONObject? =
        prefs(c).getString("config", null)?.let { runCatching { JSONObject(it) }.getOrNull() }

    /** [v1.2.24] 전화가 올 때(울림 · 받음) 설정을 미리 받아 둠 → 끊으면 서버를 기다리지 않고 콜백문자 창을 바로 띄움 */
    fun prefetchConfig(c: Context) {
        val app = c.applicationContext
        if (System.currentTimeMillis() - prefs(app).getLong("config_at", 0) < 15_000L) return // 방금 받았으면 또 안 받음
        Thread { runCatching { fetchConfig(app) } }.start()
    }

    /** [v1.2.24] 이번 통화가 시작된 뒤(울리기 1분 전부터) 받아 둔 설정이 있으면 그걸 바로, 없으면 서버에서 */
    fun configForCall(c: Context): JSONObject? {
        val p = prefs(c)
        val at = p.getLong("config_at", 0)
        val start = p.getLong("ph_at", 0)
        if (start > 0 && at >= start - 60_000L && System.currentTimeMillis() - at < 3 * 3600_000L) cachedConfig(c)?.let { return it }
        return fetchConfig(c)
    }

    /** 서버에서 새로 받기 (실패하면 저장된 것) — 반드시 백그라운드에서 호출 */
    fun fetchConfig(c: Context, timeoutMs: Int = 3500): JSONObject? {
        val p = prefs(c)
        val token = p.getString("token", null) ?: return cachedConfig(c)
        val api = p.getString("api", "https://api.codiya.kr")!!
        return try {
            val url = URL("$api/v1/callback/config?token=" + URLEncoder.encode(token, "UTF-8"))
            val con = (url.openConnection() as HttpURLConnection).apply {
                connectTimeout = timeoutMs; readTimeout = timeoutMs
            }
            val code = con.responseCode
            val body = (if (code in 200..299) con.inputStream else con.errorStream)?.bufferedReader()?.readText() ?: ""
            con.disconnect()
            val j = JSONObject(body)
            if (j.optBoolean("ok")) {
                p.edit().putString("config", body).putLong("config_at", System.currentTimeMillis()).apply()
                syncBlocked(c, j)
                cacheImages(c, j)
                j
            } else cachedConfig(c)
        } catch (e: Exception) {
            cachedConfig(c)
        }
    }

    // ---------- 사진 문자용 사진 (미리 받아두기) ----------
    fun imageFile(c: Context, url: String): java.io.File {
        val dir = java.io.File(c.cacheDir, "cb_img").apply { mkdirs() }
        val name = MessageDigest.getInstance("MD5").digest(url.toByteArray()).joinToString("") { "%02x".format(it) }
        return java.io.File(dir, "$name.jpg")
    }

    /** 사진을 받아둠 (이미 있으면 그대로) → 파일 또는 null. 백그라운드에서 */
    fun downloadImage(c: Context, url: String, timeoutMs: Int = 6000): java.io.File? {
        if (!url.startsWith("https://")) return null
        val f = imageFile(c, url)
        if (f.exists() && f.length() > 0) return f
        return try {
            val con = (URL(url).openConnection() as HttpURLConnection).apply { connectTimeout = timeoutMs; readTimeout = timeoutMs }
            if (con.responseCode !in 200..299) { con.disconnect(); return null }
            val tmp = java.io.File(f.path + ".part")
            con.inputStream.use { inp -> tmp.outputStream().use { inp.copyTo(it) } }
            con.disconnect()
            if (tmp.length() > 0 && tmp.renameTo(f)) f else null
        } catch (_: Exception) {
            null
        }
    }

    private fun cacheImages(c: Context, cfg: JSONObject) {
        val arr = cfg.optJSONArray("templates") ?: return
        for (i in 0 until arr.length()) {
            val t = arr.optJSONObject(i) ?: continue
            if (t.optBoolean("mms")) downloadImage(c, t.optString("image"))
        }
    }

    // ---------- 하루 1번 (중복 방지) ----------
    fun sentToday(c: Context, hash: String, cfg: JSONObject?): Boolean {
        val p = prefs(c)
        if (p.getString("sent_day", "") == today() && (p.getStringSet("sent_hashes", emptySet()) ?: emptySet()).contains(hash)) return true
        val arr = cfg?.optJSONArray("sent_today") ?: return false
        if (cfg.optString("today") != today()) return false
        for (i in 0 until arr.length()) if (arr.optString(i) == hash) return true
        return false
    }

    fun markSent(c: Context, hash: String) {
        val p = prefs(c)
        val set = if (p.getString("sent_day", "") == today()) HashSet(p.getStringSet("sent_hashes", emptySet()) ?: emptySet()) else HashSet()
        set.add(hash)
        p.edit().putString("sent_day", today()).putStringSet("sent_hashes", set).apply()
    }

    // ---------- 발송 기록 → 서버 ----------
    fun queueLog(c: Context, tplId: Int, digits: String, kind: String, result: String) {
        val p = prefs(c)
        val arr = runCatching { JSONArray(p.getString("logq", "[]")) }.getOrDefault(JSONArray())
        arr.put(JSONObject().put("tpl_id", tplId).put("mask", mask(digits)).put("hash", hash(digits)).put("kind", kind).put("result", result))
        p.edit().putString("logq", arr.toString()).apply()
    }

    /** 쌓인 기록 보내기 — 백그라운드에서 */
    @Synchronized
    fun flushLogs(c: Context) {
        val p = prefs(c)
        val token = p.getString("token", null) ?: return
        val api = p.getString("api", "https://api.codiya.kr")!!
        val arr = runCatching { JSONArray(p.getString("logq", "[]")) }.getOrDefault(JSONArray())
        if (arr.length() == 0) return
        try {
            val con = (URL("$api/v1/callback/log").openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"; doOutput = true; connectTimeout = 5000; readTimeout = 8000
                setRequestProperty("Content-Type", "application/json")
            }
            con.outputStream.use { it.write(JSONObject().put("token", token).put("items", arr).toString().toByteArray()) }
            val code = con.responseCode
            con.disconnect()
            // 성공했거나 다시 보내도 소용없는 경우(로그인 연결 안 됨 등) 비우기
            if (code in 200..299 || code == 403 || code == 404) {
                val now = runCatching { JSONArray(p.getString("logq", "[]")) }.getOrDefault(JSONArray())
                val rest = JSONArray()
                for (i in arr.length() until now.length()) rest.put(now.get(i))
                p.edit().putString("logq", rest.toString()).apply()
            }
        } catch (_: Exception) {
        }
    }
}
