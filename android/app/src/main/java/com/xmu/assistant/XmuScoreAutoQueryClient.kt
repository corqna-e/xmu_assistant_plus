package com.xmu.assistant

import android.util.Base64
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.net.URL
import java.net.URLEncoder
import java.security.SecureRandom
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

class XmuScoreAutoQueryClient internal constructor(
    private val username: String,
    private val password: String,
    cookieHeader: String = "",
    private val transport: QueryHttpTransport = OkHttpQueryTransport(),
    private val base64Encoder: (ByteArray) -> String = {
        Base64.encodeToString(it, Base64.NO_WRAP)
    },
    private val executorFactory: (Int) -> ExecutorService = { size ->
        Executors.newFixedThreadPool(size)
    },
    private val mayRelogin: () -> Boolean = { true },
) {
    private val jar = XmuScoreCookieJar().apply { seed(cookieHeader) }
    private val random = SecureRandom()

    fun cookieHeader(): String = jar.header()

    /**
     * 强制建立/续登教务会话（完整 CAS 登录，受进程级单飞门保护），返回最新 cookie。
     * 与成绩链路同构：业务接口判定会话过期后调用；mayRelogin 拒绝时抛 MainSessionExpiredException。
     */
    fun forceAcademicLogin(): String {
        if (!mayRelogin()) throw MainSessionExpiredException()
        loginAndGetToken()
        return jar.header()
    }

    /**
     * Makes sure the existing XMU academic session is usable and returns the
     * cookie jar for other academic services, such as the schedule endpoint.
     */
    fun ensureAcademicSession(): String {
        termsWithSessionFallback()
        return jar.header()
    }

    /**
     * 教务会话保温探测（单请求）：验证既有 Cookie 是否仍有效。
     * 教务会话多为滑动过期——App 启动时轻探一次可保持热态，减少用户打开
     * 成绩/课表页时的完整 CAS 认证链。绝不触发续登（调用方应传 mayRelogin=false
     * 双保险）；返回会话是否有效（网络失败一律视为无效，不区分原因）。
     */
    fun probeAcademicSession(): Boolean =
        runCatching { termsWithSessionFallback().isNotEmpty() }.getOrDefault(false)

    /**
     * Opens the schedule application after establishing the shared academic
     * login. XMU assigns a separate appShow entry to wdkbapp, so a valid score
     * session alone is not sufficient to initialize the schedule application.
     *
     * 提速：不再先探测成绩学期列表（fetchTerms 与课表无关，纯浪费一个请求）；
     * 直接用 appShow 打开课表应用，它自身就能验证会话——会话过期时会重定向
     * 到统一登录页，据此判定是否需要续登。已知学期课表链路从 4 个串行请求
     * 减到 3 个（appShow + 学期列表 + 课表）。
     */
    fun ensureScheduleSession(): String {
        if (jar.header().isBlank()) {
            if (mayRelogin()) loginAndGetToken() else throw MainSessionExpiredException()
            val opened = openScheduleApp()
            // 与已有会话分支同构：登录后仍需确认会话真实落地（密码错误/回登录页时
            // jar 里可能只有 ids cookie 而 jw 会话未建立，不允许返回"已就绪"）。
            if (opened.isScheduleLoginLanding()) throw MainSessionExpiredException()
            return jar.header()
        }
        val opened = openScheduleApp()
        if (opened.isScheduleLoginLanding()) {
            if (!mayRelogin()) throw MainSessionExpiredException()
            loginAndGetToken()
            // 续登后同样校验会话落地：若仍回登录页，说明续登未真正建立 jw 会话，
            // 立即抛会话过期（避免调用方拿"未就绪"的 cookie 继续请求 → 再次触发续登，
            // 造成单次操作两次 CAS 登录，风控暴露翻倍）。
            if (openScheduleApp().isScheduleLoginLanding()) throw MainSessionExpiredException()
        }
        return jar.header()
    }

    private fun openScheduleApp(): ScoreResponse =
        follow(
            "https://jw.xmu.edu.cn/appShow?appId=$SCHEDULE_APP_ID",
            operation = NetworkOperation.SCHEDULE,
        )

    /**
     * Uses only an already-valid academic session. It never sends identity
     * credentials and deliberately reports one opaque failure class instead
     * of attempting a recovery login.
     */
    fun fetchScoresFromExistingSession(): List<XmuScoreRecord> {
        if (jar.header().isBlank()) throw ExistingScoreSessionUnavailable()
        val terms = runCatching { fetchTerms() }.getOrElse { throw ExistingScoreSessionUnavailable() }
            .mapNotNull { term ->
                val termCode = term.optRealString("XNXQDM")
                termCode.takeIf { it.isNotBlank() }?.let { ScoreTerm(it, term.optRealString("XNXQDM_DISPLAY").ifBlank { it }) }
            }
        val results = fetchTermWave(terms)
        if (results.any { it.error != null }) throw ExistingScoreSessionUnavailable()
        return results.flatMap { result ->
            result.rows.orEmpty().map { score -> score.toScoreRecord(result.term.code, result.term.name) }
        }.distinctBy { distinctKeyOf(it) }
    }

    internal fun fetchScores(): ScoreFetchResult {
        val terms = termsWithSessionFallback()
            .mapNotNull { term ->
                val termCode = term.optRealString("XNXQDM")
                termCode.takeIf { it.isNotBlank() }?.let {
                    ScoreTerm(termCode, term.optRealString("XNXQDM_DISPLAY").ifBlank { termCode })
                }
            }
        val firstWave = fetchTermWave(terms)
        val failedTerms = firstWave.filter { it.error != null }.map { it.term }
        // 部分成绩项失败时，仅当存在「会话失效类」失败（ScoreSessionExpiredException）才重登重试；
        // 纯网络抖动（IOException）与格式异常（ScoreJsonFormatException）都保持失败：
        // - IOException：弱网时避免触发重复 CAS 登录
        //   - 格式异常（含 5xx/非鉴权 4xx/服务端坏页）：数据或服务问题，重登也无法修复，登录只会白打一次
        val reloginNeeded = firstWave.any { it.error is ScoreSessionExpiredException }
        val retriedByCode = if (failedTerms.isEmpty() || !reloginNeeded || !mayRelogin()) {
            emptyMap()
        } else {
            loginAndGetToken()
            fetchTermWave(failedTerms).associateBy { it.term.code }
        }
        val failures = mutableListOf<String>()
        var firstFailure: Throwable? = null
        val records = firstWave.flatMap { first ->
            val final = if (first.error == null) first else retriedByCode[first.term.code] ?: first
            val rows = final.rows
            if (rows == null) {
                if (firstFailure == null) firstFailure = final.error
                failures += "${final.term.name.ifBlank { final.term.code }}:${final.error?.message.orEmpty()}"
                emptyList()
            } else {
                rows.map { score -> score.toScoreRecord(final.term.code, final.term.name) }
            }
        }.distinctBy { distinctKeyOf(it) }
        if (records.isEmpty() && failures.isNotEmpty()) {
            // 全部学期失败：抛出第一个真实错误，让上层正确区分网络/会话/格式问题，
            // 而不是统一误报为「格式异常」。
            throw firstFailure ?: error("成绩接口返回格式异常")
        }
        return ScoreFetchResult(records, failures.map { it.substringBefore(":") })
    }

    /** 去重键：含课序号（KXH），同学期同课程重修/补考/多次开课不会被误删。 */
    private fun distinctKeyOf(record: XmuScoreRecord): String =
        "${record.term}|${record.courseCode}|${record.courseSeq}|${record.courseName}|${record.score}|${record.resultText}"

    private fun termsWithSessionFallback(): List<JSONObject> {
        if (jar.header().isBlank()) {
            if (mayRelogin()) loginAndGetToken() else throw MainSessionExpiredException()
            return fetchTerms()
        }
        return try {
            fetchTerms()
        } catch (error: Throwable) {
            // 仅「会话失效」（ScoreSessionExpiredException：401/403/重定向 ids/登录页特征）才续登；
            // 网络抖动/格式异常（含 5xx、非鉴权 4xx、服务端坏页）直接抛出，
            // 避免服务端或网络问题触发重复 CAS 登录；
            // 会话世代已变化也直接抛出，陈旧请求禁止续登。
            if (error is ScoreSessionExpiredException && mayRelogin()) {
                loginAndGetToken()
                return fetchTerms()
            }
            throw error
        }
    }

    private fun fetchTermWave(terms: List<ScoreTerm>): List<TermRowsResult> =
        boundedParallelMap(
            items = terms,
            maxParallel = MAX_PARALLEL_TERMS,
            executorFactory = executorFactory,
        ) { term ->
            runCatching { fetchRows(term.code) }
                .fold(
                    onSuccess = { rows -> TermRowsResult(term, rows, null) },
                    onFailure = { error -> TermRowsResult(term, null, error) },
                )
        }

    private fun JSONObject.toScoreRecord(termCode: String, termName: String): XmuScoreRecord {
        // Copied from docs/vendor/XMUScoreAutoQuery/app.py:
        // if score['DJCJLXDM_DISPLAY'] == '百分制' and ...
        val isPercentScore = optString("DJCJLXDM_DISPLAY") == "百分制"
        val rawScore = optRealString("ZCJ").trim()
        val numericScore = rawScore.toDoubleOrNull()
        val officialPoint = optString("XFJD").trim().toDoubleOrNull()
        // 等级制课程按换算表补绩点，并纳入 GPA 统计；
        // 取不到合法字母等级（中文五级制、P/NP、—）时保持 null，不参与统计。
        val nonPercentGrade = if (isPercentScore) null else nonPercentResultText(this, rawScore)
        val letterPoint = nonPercentGrade?.let(::gradePointForLetterGrade)
        return XmuScoreRecord(
            courseCode = optRealString("KCH"),
            courseName = optRealString("KCM"),
            term = termName,
            termCode = termCode,
            credit = optString("XF").toDoubleOrNull() ?: 0.0,
            score = if (isPercentScore) numericScore else null,
            gradePoint = if (isPercentScore) officialPoint else letterPoint,
            gradeMode = scoreGradeMode(this),
            resultText = if (isPercentScore) rawScore else nonPercentGrade ?: "—",
            countsForStatistics = if (isPercentScore) {
                numericScore != null && officialPoint != null
            } else {
                letterPoint != null
            },
            countsForCompletedCredit = earnsCompletedCredit(this, rawScore),
            // 课序号：同学期同课程多次开课/重修/补考用 KXH 区分（去重键依赖，避免误删合法记录）
            courseSeq = optRealString("KXH"),
        )
    }

    /**
     * 非百分制（等级制/五级制等）成绩文本提取。
     *
     *说明不是缓存问题，
     * 而是教务这一行的等级值根本不在原先硬编码的字段列表里，最后回退成了模式名。
     * 这里改为「已知字段 + 整行扫描」两级兜底：只要这一行里任何字段的值是一个
     * 合法等级文本（A/A-/B+/优/优秀/及格…），就把它取出来；模式名（等级制等）
     * 一律不算成绩。实在找不到时显示「—」，不再把「等级制」当成成绩误导用户。
     */
    private fun nonPercentResultText(score: JSONObject, rawScore: String): String {
        val mode = score.optRealString("DJCJLXDM_DISPLAY")
        if (isTwoLevelMode(mode)) {
            return if (earnsCompletedCredit(score, rawScore)) "P" else "NP"
        }
        val grade = findGradeText(score)
            ?: rawScore.trim().takeIf { isGradeText(it) }
        if (grade == null) {
            // 诊断日志：若仍取不到等级，logcat 里会留下整行原始字段，便于下次精确定位。
            Log.w("XmuScoreDebug", "no grade text in non-percent row: $score")
        }
        return grade ?: "—"
    }

    /** 已知成绩字段按可信度排序；不同学期/接口版本字段名可能带后缀或前缀。 */
    private val gradeFieldNames = listOf(
        "ZCJ_DISPLAY", "CJ_DISPLAY", "DJCJ_DISPLAY", "DJCJMC", "DJMC", "CJMC",
        "DJCJ", "CJ", "XSCJ", "KSCJ", "ZPCJ", "DJ", "ZCJ",
    )

    /** 先查已知字段，再扫描整行所有字段，返回第一个合法等级文本。 */
    private fun findGradeText(score: JSONObject): String? {
        gradeFieldNames.forEach { key ->
            val value = score.optRealString(key).trim()
            if (isGradeText(value)) return value
        }
        val keys = score.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            // 兜底扫描只认「成绩/等级」语义字段，避免把无关的 A/B 标记误当成等级
            if (!key.contains("CJ", true) && !key.contains("DJ", true) &&
                !key.contains("GRADE", true) && !key.contains("LEVEL", true) &&
                !key.contains("SCORE", true)
            ) continue
            val value = score.optRealString(key).trim()
            if (isGradeText(value)) return value
        }
        return null
    }

    private fun scoreGradeMode(score: JSONObject): String {
        val mode = score.optRealString("DJCJLXDM_DISPLAY")
        return if (isTwoLevelMode(mode)) "P/NP" else mode
    }

    private fun isTwoLevelMode(mode: String): Boolean =
        mode == "两级制" || mode.equals("P/NP", ignoreCase = true)

    private fun earnsCompletedCredit(score: JSONObject, rawScore: String): Boolean {
        val values = (listOf(rawScore) + gradeFieldNames.map { score.optRealString(it) })
            .map { it.trim() }.filter { it.isNotBlank() }
        // 等级制里 F/NP/不及格 等明确未通过，不应计入已完成学分。
        // 单字母 F 只做精确匹配（否则 "F" 会命中任意含 F 的无关字段），
        // 多字符失败标记才允许包含匹配（如「补考不及格」）。
        if (values.any { value ->
                failingGradeTexts.any { fail -> value == fail || (fail.length > 1 && fail in value) }
            }
        ) return false
        return rawScore.toDoubleOrNull()?.let { it >= 60.0 } ?: true
    }

    private fun loginAndGetToken() {
        // academic 域 CAS 登录跨模块单飞：成绩/课表/恢复共用同一把进程级门，
        // 已在途则本次请求作废（抛「登录处理中」，绝不判会话过期——冷启动首刷
        // 课表正在登录时成绩紧接着撞门，旧实现会弹「教务登录已过期」）。
        if (!ProcessSessionRecovery.coordinator.tryStartAcademicCasLogin()) {
            throw AcademicLoginInProgressException()
        }
        try {
            // 登录冷却（进程级）：服务端限流（登录页异常/登录失败）后短时间内不再尝试登录，
            // 避免限流窗口内反复打 CAS 登录延长风控（2026-08-17 体检：403 循环 bug 曾导致
            // 同账号短时间 20+ 次登录被 ids 限流，登录页不再返回表单）。
            // 时间源用 System.nanoTime()：单调时钟（用户改系统时间无法绕过冷却，
            // 且 JVM 单测可用——SystemClock 在 JVM 抛 not mocked）。
            if (loginCooldownActive(lastLoginBlockedAtNanos)) {
                throw AcademicLoginBlockedException("教务登录请求过于频繁，请约 30 分钟后重试")
            }
            jar.clear()
            val oauthLoginUrl = "https://ids.xmu.edu.cn/authserver/login?type=userNameLogin&service=https://jw.xmu.edu.cn/login?service=https://jw.xmu.edu.cn/new/index.html"
            val page = request(oauthLoginUrl)
            val salt = extractInput(page.body, "pwdEncryptSalt", useId = true)
            JwDebugLog.d("login: page code=${page.code} saltLen=${salt.length} ltLen=${extractInput(page.body, "lt").length} len=${page.body.length}")
            JwDebugLog.d("login: pageHead=${page.body.take(500).replace('\n', ' ').replace('\r', ' ')}")
            // 登录页缺少密码盐：页面不是正常登录表单（限流提示页/异常页/维护页）。
            // 绝不继续（空盐加密会崩成误导性异常），也绝不在本窗口内重试登录。
            if (salt.isBlank()) {
                lastLoginBlockedAtNanos = System.nanoTime()
                throw AcademicLoginBlockedException("教务登录请求过于频繁，请约 30 分钟后重试")
            }
            val loginData = form(
                "username" to username,
                "password" to encryptAES(password, salt),
                "lt" to extractInput(page.body, "lt"),
                "dllt" to extractInput(page.body, "dllt"),
                "execution" to extractInput(page.body, "execution"),
                "_eventId" to "submit",
                "rmShown" to "1",
            )
            val posted = follow(page.url, method = "POST", body = loginData)
            JwDebugLog.d("login: posted final=${posted.url.substringAfter("xmu.edu.cn")} code=${posted.code}")
            // 提交后仍停在统一登录页（认证未通过：密码错误/风控拦截/验证码）：
            // 视为登录未完成——冷却 + 类型化抛出（密码错重试无意义，风控拦截重试更危险）。
            if (posted.isScheduleLoginLanding()) {
                lastLoginBlockedAtNanos = System.nanoTime()
                throw AcademicLoginBlockedException("教务登录未完成，请稍后再试")
            }
            // Copied from docs/vendor/XMUScoreAutoQuery/app.py:
            // session.get("https://jw.xmu.edu.cn/appShow?appId=4768574631264620", allow_redirects=True)
            val appShow = follow("https://jw.xmu.edu.cn/appShow?appId=4768574631264620")
            JwDebugLog.d("login: appShow final=${appShow.url.substringAfter("xmu.edu.cn")} code=${appShow.code} jarLen=${jar.header().length}")
            // 登录成功但应用入口仍回登录页（jw 会话未建立，如 545 中间态）：
            // 同上处理——会话未落地，冷却 + 类型化抛出，绝不把无效 cookie 交回上层。
            if (appShow.isScheduleLoginLanding()) {
                lastLoginBlockedAtNanos = System.nanoTime()
                throw AcademicLoginBlockedException("教务登录未完成，请稍后再试")
            }
        } finally {
            ProcessSessionRecovery.coordinator.finishAcademicCasLogin()
        }
    }

    private fun fetchTerms(): List<JSONObject> =
        rowsFromDataBlock(
            postForm(
                // Copied from docs/vendor/XMUScoreAutoQuery/app.py:
                // session.post("https://jw.xmu.edu.cn/jwapp/sys/cjcx/modules/cjcx/cxycjdxnxq.do", data={"XH": username})
                "https://jw.xmu.edu.cn/jwapp/sys/cjcx/modules/cjcx/cxycjdxnxq.do",
                form("XH" to username),
            ),
            "cxycjdxnxq",
        )

    private fun fetchRows(termCode: String): List<JSONObject> =
        rowsFromDataBlock(
            postForm(
                // Copied from docs/vendor/XMUScoreAutoQuery/app.py:
                // session.post("https://jw.xmu.edu.cn/jwapp/sys/cjcx/modules/cjcx/xscjcx.do", data=parse.urlencode(query_template))
                "https://jw.xmu.edu.cn/jwapp/sys/cjcx/modules/cjcx/xscjcx.do",
                form(
                    "querySetting" to queryTemplate(termCode),
                    "*order" to "-XNXQDM,-KCH,-KXH",
                ),
            ),
            "xscjcx",
        )

    private fun queryTemplate(termCode: String): String {
        val escapedTerm = termCode.replace("\\", "\\\\").replace("'", "\\'")
        return "[{'name': 'SFYX', 'caption': '是否有效', 'linkOpt': 'AND', 'builderList': 'cbl_m_List', 'builder': 'm_value_equal', 'value': '1', 'value_display': '是'}, {'name': 'SHOWMAXCJ', 'caption': '显示最高成绩', 'linkOpt': 'AND', 'builderList': 'cbl_m_List', 'builder': 'm_value_equal', 'value': '0', 'value_display': '否'}, {'name': 'XNXQDM', 'linkOpt': 'AND', 'builder': 'equal', 'value': '$escapedTerm'}]"
    }

    private fun encryptAES(data: String, salt: String): String {
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(
            Cipher.ENCRYPT_MODE,
            SecretKeySpec(salt.toByteArray(Charsets.UTF_8), "AES"),
            IvParameterSpec(randstr(16).toByteArray(Charsets.UTF_8)),
        )
        return base64Encoder(cipher.doFinal((randstr(64) + data).toByteArray(Charsets.UTF_8)))
    }

    private fun randstr(length: Int): String {
        val chars = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789"
        return (0 until length).map { chars[random.nextInt(chars.length)] }.joinToString("")
    }

    private fun extractInput(html: String, name: String, useId: Boolean = false): String {
        val key = if (useId) "id" else "name"
        return Regex("""$key=["']${Regex.escape(name)}["'][^>]*value=["']([^"']*)["']""")
            .find(html)
            ?.groupValues
            ?.get(1)
            ?: ""
    }

    private fun postForm(url: String, body: String): String {
        val response = follow(url, method = "POST", body = body)
        // 风控红线：只有「真会话失效」（401/403/重定向到统一登录域/登录页特征）才判过期触发续登；
        // 5xx、非鉴权 4xx、服务端坏页一律归为格式异常（ScoreJsonFormatException），绝不触发 CAS 重登。
        if (response.isScoreSessionExpired()) throw ScoreSessionExpiredException()
        if (response.code !in 200..299) throw ScoreJsonFormatException("成绩接口暂时不可用")
        return response.body
    }

    private fun ScoreResponse.isScoreSessionExpired(): Boolean {
        // 落点是否可信（教务/身份域）：认证网关常用 401 拦未认证设备，
        // 通用「请先登录」字样也常见于校园网门户页，都不能当成教务会话过期。
        val trustedHost = url.isBlank() || JwSessionMarkers.isAcademicHost(url)
        if ((code == 401 || code == 403) && trustedHost) return true
        val finalUrl = url.lowercase(Locale.US)
        if ("ids.xmu.edu.cn" in finalUrl || "authserver/login" in finalUrl) return true
        val page = body.lowercase(Locale.US)
        val looksLikeHtml = page.trimStart().let { it.startsWith("<!doctype html") || it.startsWith("<html") }
        if (!looksLikeHtml) return false
        if (listOf("pwdencryptsalt", "authserver/login", "ids.xmu.edu.cn").any { it in page }) return true
        return listOf("请先登录", "未登录").any { it in page } && trustedHost
    }

    /** request/follow 模板收编于 JwHttpBase；终止域保持现状清单（未含 Keycloak，
     *成绩链路语义冻结）；异常类型与响应装饰逐字对齐原实现。 */
    private val base = JwHttpBase(transport = transport, jar = jar)

    private fun follow(
        url: String,
        method: String = "GET",
        body: String = "",
        operation: NetworkOperation = NetworkOperation.SCORES,
    ): ScoreResponse =
        base.followDecorated(
            url,
            method,
            body,
            operation = operation,
            referer = SCORE_REFERER,
            maxRedirects = MAX_REDIRECTS,
            // 重定向循环耗尽：若终点仍停在统一登录域（ids/authserver），说明是会话过期反复 bounce，
            // 应触发续登（抛会话失效）；若循环发生在教务域内部，属服务端坏跳转（数据性问题），
            // 归为格式异常，避免白打一次 CAS 登录。
            loginTerminators = JwSessionMarkers.SCORE_FOLLOW_TERMINATORS,
            onLoginTerminus = { ScoreSessionExpiredException() },
            onExhaustedNonLogin = { ScoreJsonFormatException("教务跳转次数过多") },
            responseDecorator = { current, response -> scoreResponseOf(current, response) },
        )

    /** 四字段构造单点（request/responseDecorator 原各写一份逐字相同构造，B2 收敛）。 */
    private fun scoreResponseOf(url: String, response: QueryHttpResponse): ScoreResponse =
        ScoreResponse(url, response.code, response.location, response.body)

    private fun request(
        url: String,
        method: String = "GET",
        body: String = "",
        operation: NetworkOperation = NetworkOperation.SCORES,
    ): ScoreResponse {
        // 模板本体（含 UA/Referer/Sec-Fetch 等八件）在 JwHttpBase.request；score 无
        // POST 变体头、无 IOException 包装（与原实现逐字一致）。
        val response = base.request(url, method, body, referer = SCORE_REFERER, operation = operation)
        return scoreResponseOf(url, response)
    }

    private fun rowsFromDataBlock(text: String, blockName: String): List<JSONObject> {
        val root = runCatching {
            JSONTokener(text.trim().removePrefix("\uFEFF")).nextValue() as? JSONObject
        }.getOrElse {
            throw ScoreJsonFormatException("成绩接口返回格式异常")
        } ?: return emptyList()
        val rows = root.optJSONObject("datas")
            ?.optJSONObject(blockName)
            ?.optJSONArray("rows")
            ?: JSONArray()
        return (0 until rows.length()).mapNotNull { rows.optJSONObject(it) }
    }

    private fun form(vararg pairs: Pair<String, String>): String =
        pairs.joinToString("&") { (key, value) ->
            "${encodeFormComponent(key)}=${encodeFormComponent(value)}"
        }

    private fun encodeFormComponent(value: String): String =
        URLEncoder.encode(value, "UTF-8").replace("*", "%2A")

    private fun ScoreResponse.isScheduleLoginLanding(): Boolean {
        val finalUrl = url.lowercase(Locale.US)
        if ("ids.xmu.edu.cn" in finalUrl || "authserver/login" in finalUrl) return true
        val page = body.lowercase(Locale.US)
        val looksLikeHtml = page.trimStart().let { it.startsWith("<!doctype html") || it.startsWith("<html") }
        if (!looksLikeHtml) return false
        if (listOf("pwdencryptsalt", "authserver/login", "ids.xmu.edu.cn").any { it in page }) return true
        // 「请先登录/未登录」只认教务/身份域：认证门户页同样写这两句，
        // 误判会让冷启动第一个请求就得出「登录已过期」。
        val trustedHost = url.isBlank() || JwSessionMarkers.isAcademicHost(url)
        return listOf("请先登录", "未登录").any { it in page } && trustedHost
    }

    private data class ScoreResponse(val url: String, val code: Int, val location: String?, val body: String)

    private data class ScoreTerm(val code: String, val name: String)

    private data class TermRowsResult(
        val term: ScoreTerm,
        val rows: List<JSONObject>?,
        val error: Throwable?,
    )

    companion object {
        // 等级制成绩文本识别（合并进唯一的 companion object；Kotlin 不允许两个 companion）。
        /** 成绩模式名：这些是「计分方式」，不是成绩本身。 */
        private val gradeModeNames = setOf("百分制", "等级制", "五级制", "两级制", "非百分制", "P/NP")

        /** 中文等级文本（精确匹配，避免课程名/模式名被误判）。 */
        private val chineseGradeTexts = setOf(
            "优秀", "良好", "中等", "及格", "不及格", "合格", "不合格",
            "通过", "不通过", "优", "良", "中", "差", "免修", "缓考",
        )

        /** 字母等级：A/B/C 可带 +/-，D/E/F 只有单字母（厦大等级制没有 D+、D-、F+、F-），
         *另含 P/NP/W/I/EX/S/U 等常见标记。排除不存在的组合可避免整行扫描时
         *把无关的 "D+" 之类字段误判成成绩。 */
        private val gradeTextPattern = Regex("""(?:[A-Ca-c][+-]?|[D-Fd-f]|P|NP|W|I|EX|S|U)""")

        /** 明确未通过的等级，用于已完成学分判定。 */
        private val failingGradeTexts = setOf("F", "NP", "不及格", "不合格", "不通过", "FAIL", "W", "DF", "缓考")

        private fun isGradeText(value: String): Boolean {
            if (value.isBlank() || value in gradeModeNames) return false
            return gradeTextPattern.matches(value) || value in chineseGradeTexts
        }

        private const val MAX_REDIRECTS = 16
        private const val SCORE_REFERER = "https://jw.xmu.edu.cn/new/index.html"
        // 成绩按学期并行拉取的最大并发数。真实场景 6-8 个学期，
        // 3 并发需 2-3 波串行（约 7 秒）；5 并发压到 1-2 波（约 4-5 秒）。
        // 对同一会话 5 个并发请求仍属温和，风控风险低。
        private const val MAX_PARALLEL_TERMS = 5
        private const val SCHEDULE_APP_ID = "4979568947762216"

        /** 登录被服务端拒绝/限流后的进程级冷却：窗口内不再尝试 CAS 登录（防反复打登录延长风控）。
         *时间源 System.nanoTime()：单调时钟，JVM 单测可用，用户改系统时间无法绕过。 */
        @Volatile
        private var lastLoginBlockedAtNanos: Long? = null

        private const val LOGIN_BLOCKED_COOLDOWN_NANOS = 30 * 60 * 1_000_000_000L

        // nanoTime 的原点不固定；0 不是「从未被限流」的合法哨兵值。
        // 否则设备刚启动不足 30 分钟时，首次教务登录会被误判为冷却中。
        internal fun loginCooldownActive(blockedAtNanos: Long?, nowNanos: Long = System.nanoTime()): Boolean =
            blockedAtNanos != null && nowNanos - blockedAtNanos < LOGIN_BLOCKED_COOLDOWN_NANOS

        /** 测试隔离：重置登录冷却（JVM 单测共享进程级状态，避免用例间污染）。 */
        internal fun clearLoginBlockedForTests() {
            lastLoginBlockedAtNanos = null
        }

        internal fun existingSessionOnly(
            cookieHeader: String,
            transport: QueryHttpTransport = OkHttpQueryTransport(),
            executorFactory: (Int) -> ExecutorService = { size -> Executors.newFixedThreadPool(size) },
        ) = XmuScoreAutoQueryClient(
            username = "",
            password = "",
            cookieHeader = cookieHeader,
            transport = transport,
            executorFactory = executorFactory,
        )
    }
}

internal class ExistingScoreSessionUnavailable : IllegalStateException()

/** 成绩拉取结果：记录 + 失败学期名列表（部分学期失败时上层可提示，避免静默缺项）。 */
internal data class ScoreFetchResult(
    val records: List<XmuScoreRecord>,
    val failedTermNames: List<String> = emptyList(),
)

/**
 * 教务 CAS 登录单飞门被占（其他模块的 academic 登录在途）。
 *
 * 与「会话过期」严格区分：此时凭据和会话都没问题，只是本次请求撞上了在途登录，
 * 稍后重试即可。冷启动首刷多模块串行（课表/成绩/考试）时若把这种情况当成过期，
 * 用户会看到「教务登录已过期」，而实际登录正在进行——这是误报的根因。
 */
internal class AcademicLoginInProgressException :
    IllegalStateException("教务登录处理中，请稍候重试")

/**
 * 登录页异常/被服务端拒绝（如限流提示页、验证码页、维护页——登录页缺少密码盐）。
 * 与"会话失效"严格区分：**绝不触发重试登录**（重试只会增加登录次数，延长风控；
 * 且空盐加密会抛误导性的 IllegalArgumentException）。
 */
internal class AcademicLoginBlockedException(message: String = "教务登录请求过于频繁，请稍后再试") : IllegalStateException(message)

/**
 * 成绩接口「真会话失效」（401/403/重定向到统一登录域/登录页特征）。
 * 与格式/网络异常严格区分：**只有它允许触发 academic CAS 续登**（风控红线：
 * 5xx、非鉴权 4xx、服务端坏页、网络抖动绝不重登）。
 */
internal class ScoreSessionExpiredException : IllegalStateException("成绩接口登录态失效")

/**
 * 成绩接口返回了无法解析的数据（HTML 错误页、JSON 缺字段、非法 UTF 等）。
 * 与"会话失效"严格区分：格式异常属于服务端数据问题，**绝不触发 CAS 重登**
 *。
 */
internal class ScoreJsonFormatException(message: String? = null) : IllegalStateException(message)

internal class XmuScoreCookieJar {
    private val cookies = linkedMapOf<String, String>()

    @Synchronized
    fun clear() {
        cookies.clear()
    }

    @Synchronized
    fun seed(header: String) {
        header.split(";")
            .map { it.trim() }
            .filter { "=" in it }
            .forEach { raw -> cookies[raw.substringBefore("=")] = raw }
    }

    @Synchronized
    fun read(headers: Map<String, List<String>>) {
        headers.entries
            .filter { it.key.equals("Set-Cookie", ignoreCase = true) }
            .flatMap { it.value }
            .forEach { raw ->
                val pair = raw.substringBefore(";")
                val name = pair.substringBefore("=", "")
                if (name.isNotBlank()) cookies[name] = pair
            }
    }

    @Synchronized
    fun header(): String = cookies.values.joinToString("; ")
}
