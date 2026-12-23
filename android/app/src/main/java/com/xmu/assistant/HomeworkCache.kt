package com.xmu.assistant

import android.content.Context
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * 作业缓存格式版本：仅当旧格式无法安全解析时才递增；新增可选字段向后兼容，不清空老缓存。
 * v2 缺测试满分/次数字段，读出后 `examDetailLoaded=false`，按 `submitted` 兜底，不误伤。
 */
internal const val HOMEWORK_CACHE_VERSION = 3
private const val MIN_SUPPORTED_CACHE_VERSION = 2

/**
 * 作业磁盘缓存。
 *
 * 按账号摘要分文件存放（`homework_cache_<digest>.json`），频繁切换账号互不覆盖、
 * 也互不串号；旧版单文件 `homework_cache.json` 只作为同账号迁移来源读取。
 * 文件放在应用专属 `filesDir`，**不写下载目录**——作业描述是平台数据，
 * 用户不需要在文件管理器里看到它。
 */
internal data class HomeworkCacheSnapshot(
    val accountKey: String,
    val items: List<HomeworkItem>,
    val courseCount: Int,
    val academicYear: String,
    val failedCourseCount: Int,
    val updatedAtMillis: Long,
    val schemaVersion: Int = HOMEWORK_CACHE_VERSION,
)

private const val LEGACY_CACHE_FILE = "homework_cache.json"
private const val CACHE_FILE_PREFIX = "homework_cache_"
private const val TAG = "HomeworkCache"
private val writeLock = Any()

/** 账号摘要：缓存只用来判断是不是同一账号，不落学号明文。 */
internal fun homeworkAccountKey(username: String): String {
    if (username.isBlank()) return ""
    val digest = runCatching {
        java.security.MessageDigest.getInstance("SHA-256")
            .digest(username.toByteArray(Charsets.UTF_8))
    }.getOrNull() ?: return username.hashCode().toString()
    return digest.joinToString("") { "%02x".format(it) }
}

private fun cacheFileName(accountKey: String): String = "$CACHE_FILE_PREFIX$accountKey.json"

internal fun homeworkCacheToJson(snapshot: HomeworkCacheSnapshot): String {
    val rows = JSONArray()
    snapshot.items.forEach { item ->
        val attachmentRows = JSONArray()
        item.attachments.forEach { file ->
            attachmentRows.put(
                JSONObject()
                    .put("id", file.id)
                    .put("name", file.name)
                    .put("type", file.type),
            )
        }
        rows.put(
            JSONObject()
                .put("id", item.id)
                .put("courseId", item.courseId)
                .put("courseName", item.courseName)
                .put("title", item.title)
                .put("deadlineMillis", item.deadlineMillis ?: JSONObject.NULL)
                .put("submitted", item.submitted)
                .put("closed", item.closed)
                .put("scorePublished", item.scorePublished)
                .put("score", item.score)
                .put("homeworkType", item.homeworkType)
                .put("description", item.description)
                .put("submitCount", item.submitCount)
                .put("attachments", attachmentRows)
                .put("allowRetract", item.allowRetract)
                .put("isPracticeMode", item.isPracticeMode)
                .put("attemptLimit", item.attemptLimit)
                .put("fullMarks", item.fullMarks)
                .put("attemptsUsed", item.attemptsUsed)
                .put("examDetailLoaded", item.examDetailLoaded),
        )
    }
    return JSONObject()
        .put("schemaVersion", snapshot.schemaVersion)
        .put("accountKey", snapshot.accountKey)
        .put("items", rows)
        .put("courseCount", snapshot.courseCount)
        .put("academicYear", snapshot.academicYear)
        .put("failedCourseCount", snapshot.failedCourseCount)
        .put("updatedAtMillis", snapshot.updatedAtMillis)
        .toString()
}

internal fun homeworkCacheFromJson(value: String): HomeworkCacheSnapshot = runCatching {
    if (value.isBlank()) return@runCatching HomeworkCacheSnapshot("", emptyList(), 0, "", 0, 0L)
    val root = JSONObject(value)
    val version = root.optInt("schemaVersion", 0)
    if (version !in MIN_SUPPORTED_CACHE_VERSION..HOMEWORK_CACHE_VERSION) {
        return@runCatching HomeworkCacheSnapshot("", emptyList(), 0, "", 0, 0L)
    }
    val rows = root.optJSONArray("items") ?: JSONArray()
    val items = ArrayList<HomeworkItem>(rows.length())
    for (index in 0 until rows.length()) {
        val obj = rows.optJSONObject(index) ?: continue
        val id = obj.optString("id")
        val title = obj.optString("title")
        if (id.isBlank() || title.isBlank()) continue
        val deadline = if (obj.isNull("deadlineMillis")) null else obj.optLong("deadlineMillis")
        val attachments = obj.optJSONArray("attachments")?.let { array ->
            (0 until array.length()).mapNotNull { index ->
                val item = array.optJSONObject(index)
                if (item != null) {
                    val name = item.optString("name").takeIf { it.isNotBlank() } ?: return@mapNotNull null
                    HomeworkAttachment(
                        id = item.optString("id"),
                        name = name,
                        type = item.optString("type"),
                    )
                } else {
                    array.optString(index).takeIf { it.isNotBlank() }?.let { HomeworkAttachment("", it) }
                }
            }
        }.orEmpty()
        items += HomeworkItem(
            id = id,
            courseId = obj.optString("courseId"),
            courseName = obj.optString("courseName"),
            title = title,
            deadlineMillis = deadline,
            submitted = obj.optBoolean("submitted"),
            closed = obj.optBoolean("closed"),
            scorePublished = obj.optBoolean("scorePublished"),
            score = obj.optString("score"),
            homeworkType = obj.optString("homeworkType"),
            description = obj.optString("description"),
            submitCount = obj.optInt("submitCount"),
            attachments = attachments,
            allowRetract = obj.optBoolean("allowRetract", false),
            isPracticeMode = obj.optBoolean("isPracticeMode", false),
            attemptLimit = obj.optInt("attemptLimit", 0),
            fullMarks = obj.optDouble("fullMarks", 0.0).takeIf { !it.isNaN() } ?: 0.0,
            attemptsUsed = obj.optInt("attemptsUsed", 0),
            examDetailLoaded = obj.optBoolean("examDetailLoaded", false),
        )
    }
    HomeworkCacheSnapshot(
        accountKey = root.optString("accountKey"),
        items = items,
        courseCount = root.optInt("courseCount"),
        academicYear = root.optString("academicYear"),
        failedCourseCount = root.optInt("failedCourseCount"),
        updatedAtMillis = root.optLong("updatedAtMillis"),
    )
}.getOrDefault(HomeworkCacheSnapshot("", emptyList(), 0, "", 0, 0L))

private fun readCacheFile(file: File): HomeworkCacheSnapshot =
    if (!file.exists() || file.length() == 0L) {
        HomeworkCacheSnapshot("", emptyList(), 0, "", 0, 0L)
    } else {
        runCatching { homeworkCacheFromJson(file.readText()) }
            .getOrDefault(HomeworkCacheSnapshot("", emptyList(), 0, "", 0, 0L))
    }

/** 读取指定账号的缓存；找不到则尝试旧版单文件（仅当账号摘要一致时迁移）。 */
internal fun loadHomeworkCache(context: Context, accountKey: String): HomeworkCacheSnapshot = runCatching {
    if (accountKey.isBlank()) return@runCatching HomeworkCacheSnapshot("", emptyList(), 0, "", 0, 0L)
    val perAccount = File(context.filesDir, cacheFileName(accountKey))
    val found = readCacheFile(perAccount)
    if (found.accountKey == accountKey && found.items.isNotEmpty()) return@runCatching found
    val legacy = readCacheFile(File(context.filesDir, LEGACY_CACHE_FILE))
    if (legacy.accountKey == accountKey) legacy else HomeworkCacheSnapshot("", emptyList(), 0, "", 0, 0L)
}.getOrDefault(HomeworkCacheSnapshot("", emptyList(), 0, "", 0, 0L))

/** 读取最近一次写入的账号缓存（桌面组件无账号上下文时使用）。 */
internal fun loadHomeworkCache(context: Context): HomeworkCacheSnapshot = runCatching {
    val newest = context.filesDir.listFiles { file ->
        file.isFile && file.name.startsWith(CACHE_FILE_PREFIX) && file.name.endsWith(".json")
    }?.maxByOrNull { it.lastModified() }
    if (newest != null) {
        val found = readCacheFile(newest)
        if (found.items.isNotEmpty()) return@runCatching found
    }
    readCacheFile(File(context.filesDir, LEGACY_CACHE_FILE))
}.getOrDefault(HomeworkCacheSnapshot("", emptyList(), 0, "", 0, 0L))

/** 原子写入指定账号缓存：`.tmp` 写完再替换，避免崩溃留下半份 JSON。 */
internal fun saveHomeworkCache(context: Context, snapshot: HomeworkCacheSnapshot) {
    val accountKey = snapshot.accountKey
    if (accountKey.isBlank()) return
    runCatching {
        val json = homeworkCacheToJson(snapshot.copy(schemaVersion = HOMEWORK_CACHE_VERSION))
        synchronized(writeLock) {
            val target = File(context.filesDir, cacheFileName(accountKey))
            val temp = File(context.filesDir, "${cacheFileName(accountKey)}.tmp")
            try {
                temp.writeText(json)
                var renamed = runCatching {
                    Files.move(
                        temp.toPath(),
                        target.toPath(),
                        StandardCopyOption.ATOMIC_MOVE,
                        StandardCopyOption.REPLACE_EXISTING,
                    )
                    true
                }.getOrDefault(false)
                if (!renamed) {
                    for (attempt in 1..3) {
                        Thread.sleep(20)
                        renamed = runCatching {
                            Files.move(
                                temp.toPath(),
                                target.toPath(),
                                StandardCopyOption.ATOMIC_MOVE,
                                StandardCopyOption.REPLACE_EXISTING,
                            )
                            true
                        }.getOrDefault(false)
                        if (renamed) break
                    }
                }
                if (!renamed) temp.delete()
            } catch (e: Throwable) {
                temp.delete()
                throw e
            }
        }
    }.onFailure { Log.w(TAG, "作业缓存写入失败：${it.message}", it) }
}
