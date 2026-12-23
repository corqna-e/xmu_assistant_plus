package com.xmu.assistant

import android.content.Context
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/**
 * 各学年排名的「第一次抓取」（v311）。
 *
 * 口径按用户确认：一个学年有「含校选 / 不含校选」两档，两档分开记录、分开间隔。
 * 登录后延迟 30 秒启动，一次冷启动只处理一档，直到所有档位都成功取过一次。
 * 已成功取回结果的档位永久记一次，失败不记、下次冷启动继续；
 * 已有教务计算记录时只读取复用，绝不重复提交申请。
 *
 * 全程静默：不弹 Toast、不抢页面。请求门沿用 "rankings"，与排名页互斥。
 */
internal class RankFirstFetch(
    private val context: Context,
    private val settings: AssistantSettings,
    private val gate: RequestGate,
    private val epoch: SessionEpoch,
    private val owner: SessionOwner,
    private val scope: CoroutineScope,
    private val loggedIn: () -> Boolean,
    private val cookie: () -> String,
    private val academicCookie: () -> String,
    private val saveCookie: (String) -> Unit,
    private val username: () -> String,
    private val password: () -> String,
    private val fingerprint: () -> String,
) {
    /** 等待教务计算的节奏，与排名页一致；失败就留到下次冷启动，不无限等。 */
    private val pollDelays = listOf(3000L, 3000L, 8000L, 8000L, 8000L, 8000L, 8000L)

    /** 进程级单飞：一次冷启动只跑一档，登录回调重复触发也不会叠发。 */
    private var startedThisProcess = false

    fun start() {
        if (startedThisProcess) return
        if (!loggedIn() || cookie().isBlank()) return
        val account = username()
        val accountKey = rankDigest(account)
        // 上次有未完成的申请（pending 落盘）时先让排名页续查，不占 rankings 门也不重复提交。
        if (rankCacheFromJson(settings.rankCacheJson, accountKey).pending != null) return
        startedThisProcess = true
        val session = epoch.snapshot(owner, cookie())
        val active = { epoch.isCurrent(session) }

        scope.launchGatedRequest(gate, "rankings", Dispatchers.Main) {
            delay(30_000L)
            if (!active() || !loggedIn()) return@launchGatedRequest
            val client = try {
                XmuRankClient(academicCookie(), { old ->
                    XmuScoreAutoQueryClient(account, password(), old, mayRelogin = active).forceAcademicLogin()
                }, active)
            } catch (_: Exception) {
                return@launchGatedRequest
            }
            try {
                val choices = withContext(Dispatchers.IO) { client.ranges() }
                check(active()) { ErrorCodes.SESSION_CHANGED }
                val done = rankFirstFetchDone(settings.rankFirstFetchJson, accountKey)
                val base = rankCacheFromJson(settings.rankCacheJson, accountKey)
                // 进程被杀前已提交、尚未读到结果的申请：不重复提交；由排名页进入时续查。
                if (base.pending != null) return@launchGatedRequest
                // 按服务端顺序取第一档未完成的档位；两档的键不同，互不覆盖。
                // 逐范围缓存里已有的档位同样跳过：手动批量算过的不必冷启动再抓一次。
                val target = choices.firstOrNull {
                    val key = rankRangeFirstFetchKey(it)
                    key !in done && key !in base.results
                } ?: return@launchGatedRequest
                val targetKey = rankRangeFirstFetchKey(target)
                val already = base.result?.takeIf { rankResultFirstFetchKey(it) == targetKey } != null ||
                    base.results[targetKey] != null

                val record = if (already) null else run {
                    val records = withContext(Dispatchers.IO) { client.records() }
                    check(active()) { ErrorCodes.SESSION_CHANGED }
                    // 已有有效计算记录：只读复用，不提交申请。
                    val existing = latestCompleteRecordForRange(records, target.id)
                    if (existing != null) return@run existing

                    val now = System.currentTimeMillis()
                    val before = records.map { it.id }.toSet()
                    // 提交前先把节流点落盘，进程被杀也不会因丢失响应而自动重提。
                    val marked = base.copy(lastSubmitAt = now, lastSubmitRangeId = target.id)
                    withContext(Dispatchers.IO) {
                        settings.storeRankCache(rankCacheToJson(marked), active)
                    }
                    check(active()) { ErrorCodes.SESSION_CHANGED }
                    withContext(Dispatchers.IO) { client.submit(target.id) }

                    val pending = RankPending(before, target, now, "")
                    var found: RankRecord? = null
                    var attempt = 0
                    while (true) {
                        ensureActive()
                        check(active()) { ErrorCodes.SESSION_CHANGED }
                        val fresh = withContext(Dispatchers.IO) { client.records() }
                        val identified = runCatching { identifyRankRecord(fresh, pending) }.getOrNull()
                        if (identified != null && identified.participants > 0) {
                            found = identified
                            break
                        }
                        latestCompleteRecordForRange(fresh, target.id)?.let { found = it }
                        if (attempt >= pollDelays.size) break
                        delay(pollDelays[attempt])
                        attempt++
                    }
                    found
                }

                if (record != null) {
                    val pdf = withContext(Dispatchers.IO) { client.certificate(record.id) }
                    check(active()) { ErrorCodes.SESSION_CHANGED }
                    val text = withContext(Dispatchers.IO) {
                        runCatching {
                            PDFBoxResourceLoader.init(context.applicationContext)
                            PDDocument.load(pdf).use { document ->
                                check(document.numberOfPages in 1..10)
                                PDFTextStripper().getText(document)
                            }
                        }.getOrNull()
                    }
                    // 空白证明不记账：下次冷启动还能重试，避免把失败伪装成完成。
                    if (text == null || !Regex("\\d{10,16}").containsMatchIn(text)) return@launchGatedRequest
                    val numbers = rankNumbersFromText(text)
                    val obtained = System.currentTimeMillis()
                    val pdfFile = withContext(Dispatchers.IO) {
                        RankPdfStore.write(context, record.id, obtained, pdf)
                    }
                    val result = RankResult(
                        record.id,
                        numbers?.position ?: record.declaredRank,
                        numbers?.participants ?: record.participants.takeIf { it > 0 },
                        target.name,
                        System.currentTimeMillis(),
                        obtained,
                        record.calculatedAt,
                        fingerprint(),
                        pdfFile,
                        target.term,
                        target.withElectives,
                        target.semesters,
                    )
                    val next = base.copy(
                        result = result,
                        overall = if (isOverallWithoutElectives(target.term, target.withElectives, target.name)) {
                            result
                        } else {
                            base.overall
                        },
                        pending = null,
                        results = base.results + (targetKey to result),
                    )
                    val saved = withContext(Dispatchers.IO) {
                        settings.storeRankCache(rankCacheToJson(next), active)
                    }
                    if (!saved) return@launchGatedRequest
                }

                // 只有已取回结果（或本来就有结果）才记完成；失败留给下次冷启动。
                val nextDone = rankFirstFetchDone(settings.rankFirstFetchJson, accountKey) + targetKey
                settings.rankFirstFetchJson = rankFirstFetchStore(settings.rankFirstFetchJson, accountKey, nextDone)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // 静默：后台首抓不该打断用户；下次冷启动继续。
            } finally {
                withContext(NonCancellable) { runCatching { saveCookie(client.cookieHeader()) } }
            }
        }
    }
}
