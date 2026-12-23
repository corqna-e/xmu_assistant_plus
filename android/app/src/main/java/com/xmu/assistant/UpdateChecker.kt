package com.xmu.assistant

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject

/**
 * 应用内更新的固定配置。
 *
 * 只认 GitHub Release：本项目没有自有服务器，Release 资产是唯一的分发渠道。
 * 发布约定（见 `日志.md` 附录 A）：tag 形如 `v1.3.281`，资产名沿用
 * `虾大助手Plus-1.3-v281.apk`，版本号从资产名里的 `-vNNN` 解析，比 tag 可靠。
 */
internal object UpdateConfig {
    const val REPO = "corqna-e/xmu_assistant_plus"
    const val RELEASE_API = "https://api.github.com/repos/$REPO/releases/latest"
    const val USER_AGENT = "xmu-assistant-plus"
    /** 更新包落盘目录（应用私有，不需要任何存储权限）。 */
    const val UPDATE_DIR = "updates"
}

/** 一次「有新版本」的完整信息。 */
internal data class AppUpdateInfo(
    val versionCode: Long,
    val versionName: String,
    val notes: String,
    val apkUrl: String,
    val apkSizeBytes: Long,
)

/** 更新界面的状态机；由 MainScreen 持有，弹窗只负责画。 */
internal sealed interface UpdateUiState {
    data object Checking : UpdateUiState
    /** 发布页还没有安装包（仓库未建 Release 或资产里没有 apk）。 */
    data object NoRelease : UpdateUiState
    data class UpToDate(val versionName: String) : UpdateUiState
    data class Available(val info: AppUpdateInfo) : UpdateUiState
    data class Downloading(val progress: Int) : UpdateUiState
    data class Downloaded(val info: AppUpdateInfo) : UpdateUiState
    data class Failed(val message: String) : UpdateUiState
}

/** 发起安装的结果：`NeedPermission` 时已替用户打开「安装未知应用」授权页。 */
internal enum class InstallOutcome { Started, NeedPermission, Failed }

internal object UpdateChecker {
    /** 当前安装包的 versionName 与 versionCode。 */
    fun currentVersion(context: Context): Pair<String, Long> = runCatching {
        val info = packageInfo(context, null) ?: return@runCatching "" to 0L
        info.versionName.orEmpty() to info.longVersionCodeCompat()
    }.getOrDefault("" to 0L)

    /**
     * 查最新 Release。
     *
     * 返回 `success(null)` 的两种情况：仓库还没有任何 Release（404），
     * 或最新 Release 里没有 `.apk` 资产 —— 都表示「暂时没有可装的更新」，不是错误。
     */
    suspend fun fetchLatest(): Result<AppUpdateInfo?> = withContext(Dispatchers.IO) {
        runCatching {
            val request = Request.Builder()
                .url(UpdateConfig.RELEASE_API)
                .header("User-Agent", UpdateConfig.USER_AGENT)
                .header("Accept", "application/vnd.github+json")
                .build()
            updateClient.newCall(request).execute().use { response ->
                if (response.code == 404) return@runCatching null
                if (!response.isSuccessful) {
                    error("检查更新失败（HTTP ${response.code}）")
                }
                parseRelease(JSONObject(response.body?.string().orEmpty()))
            }
        }
    }

    /** 解析 Release JSON；没有 apk 资产时返回 null。 */
    internal fun parseRelease(json: JSONObject): AppUpdateInfo? {
        val assets = json.optJSONArray("assets") ?: JSONArray()
        var apkUrl = ""
        var apkSize = 0L
        var versionCode = 0L
        var versionName = json.optString("tag_name").removePrefix("v")
        for (index in 0 until assets.length()) {
            val asset = assets.optJSONObject(index) ?: continue
            val name = asset.optString("name")
            if (!name.endsWith(".apk", ignoreCase = true)) continue
            apkUrl = asset.optString("browser_download_url")
            apkSize = asset.optLong("size")
            // 资产名 `虾大助手Plus-1.3-v281.apk`：版本号取自 -vNNN，展示名取自中间段。
            Regex("""-v(\d+)\.apk$""").find(name)?.groupValues?.getOrNull(1)
                ?.toLongOrNull()?.let { versionCode = it }
            Regex("""-(.+)-v\d+\.apk$""").find(name)?.groupValues?.getOrNull(1)
                ?.takeIf { it.isNotBlank() }?.let { versionName = it }
            break
        }
        if (apkUrl.isBlank()) return null
        if (versionCode <= 0) {
            // 资产名不合约定时退回 tag 末尾的数字，避免整条更新被判成「无法识别」。
            versionCode = Regex("""(\d+)$""").find(json.optString("tag_name"))
                ?.groupValues?.getOrNull(1)?.toLongOrNull() ?: 0L
        }
        if (versionCode <= 0) return null
        return AppUpdateInfo(
            versionCode = versionCode,
            versionName = versionName,
            notes = json.optString("body").take(4000),
            apkUrl = apkUrl,
            apkSizeBytes = apkSize,
        )
    }

    /**
     * 下载更新包到应用私有目录，返回落盘文件。
     *
     * 用独立客户端并允许跟随重定向：Release 的 browser_download_url 会 302 到
     * objects.githubusercontent.com。这条链路不带任何 Cookie，跨主机跟随没有凭据外泄风险。
     */
    suspend fun download(
        context: Context,
        info: AppUpdateInfo,
        onProgress: (Int) -> Unit,
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            val dir = File(context.filesDir, UpdateConfig.UPDATE_DIR).apply { mkdirs() }
            val target = File(dir, "update-${info.versionCode}.apk")
            // 只留当前目标的包，旧版本残留一并清掉。
            dir.listFiles()?.forEach { if (it.name != target.name) it.delete() }
            val request = Request.Builder()
                .url(info.apkUrl)
                .header("User-Agent", UpdateConfig.USER_AGENT)
                .build()
            updateClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) error("下载失败（HTTP ${response.code}）")
                val body = response.body ?: error("下载失败（响应为空）")
                val total = body.contentLength()
                body.byteStream().use { input ->
                    target.outputStream().use { output ->
                        val buffer = ByteArray(64 * 1024)
                        var written = 0L
                        while (true) {
                            val read = input.read(buffer)
                            if (read <= 0) break
                            output.write(buffer, 0, read)
                            written += read
                            if (total > 0) onProgress(((written * 100) / total).toInt().coerceIn(0, 100))
                        }
                    }
                }
            }
            onProgress(100)
            // 落盘后立刻校验：包名、版本号、签名三项任一不符都不许进入安装流程。
            verifyApk(context, target, info)?.let {
                target.delete()
                error(it)
            }
            target
        }
    }

    /**
     * 安装包校验：返回错误文案，null 表示通过。
     *
     * 签名比对是底线 —— 更新包必须和当前安装包同一把密钥签的，否则系统也会拒绝覆盖安装，
     * 与其让用户在系统弹窗里看到莫名其妙的失败，不如在这里直接给一句人话。
     */
    internal fun verifyApk(context: Context, file: File, info: AppUpdateInfo): String? {
        val archive = packageInfo(context, file.absolutePath) ?: return "更新包无法解析，请稍后重试"
        if (archive.packageName != context.packageName) return "更新包与当前应用不是同一个应用"
        if (archive.longVersionCodeCompat() != info.versionCode) {
            return "更新包版本号与发布信息不符，请稍后重试"
        }
        val installed = signatureDigests(context, null)
        val incoming = signatureDigests(context, file.absolutePath)
        if (installed.isEmpty() || incoming.isEmpty() || installed != incoming) {
            return "更新包签名与当前应用不一致，已停止安装"
        }
        return null
    }

    /**
     * 发起系统安装。
     *
     * Android 8 起需要「安装未知应用」授权；未授权时直接跳到该应用的授权页，
     * 用户授权返回后再点一次「安装」即可，不做自动重试（避免来回弹系统页）。
     */
    fun install(context: Context, file: File): InstallOutcome {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            !context.packageManager.canRequestPackageInstalls()
        ) {
            val opened = runCatching {
                context.startActivity(
                    Intent(
                        Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:${context.packageName}"),
                    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                )
            }.isSuccess
            return if (opened) InstallOutcome.NeedPermission else InstallOutcome.Failed
        }
        return runCatching {
            val uri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                file,
            )
            context.startActivity(
                Intent(Intent.ACTION_VIEW)
                    .setDataAndType(uri, "application/vnd.android.package-archive")
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION),
            )
            InstallOutcome.Started
        }.getOrDefault(InstallOutcome.Failed)
    }

    /** 下载 / 查版本共用的客户端：允许跨主机重定向，不设整体超时（包体积大，弱网会慢）。 */
    private val updateClient: OkHttpClient by lazy {
        XmuHttpClients.download.newBuilder()
            .followRedirects(true)
            .followSslRedirects(true)
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .callTimeout(0, TimeUnit.MILLISECONDS)
            .build()
    }

    private fun packageInfo(context: Context, archivePath: String?): android.content.pm.PackageInfo? = runCatching {
        val pm = context.packageManager
        // API 28 起签名改从 signingInfo 取；26/27 仍要显式请求 GET_SIGNATURES，否则 signatures 为空。
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            PackageManager.GET_SIGNING_CERTIFICATES
        } else {
            @Suppress("DEPRECATION")
            PackageManager.GET_SIGNATURES
        }
        @Suppress("DEPRECATION")
        if (archivePath == null) pm.getPackageInfo(context.packageName, flags)
        else pm.getPackageArchiveInfo(archivePath, flags)
    }.getOrNull()

    @Suppress("DEPRECATION")
    private fun android.content.pm.PackageInfo.longVersionCodeCompat(): Long =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) longVersionCode else versionCode.toLong()

    /** 签名证书的 SHA-256 集合；新旧 API 取法不同，取不到时返回空集合（调用方按不一致处理）。 */
    private fun signatureDigests(context: Context, archivePath: String?): Set<String> = runCatching {
        val info = packageInfo(context, archivePath) ?: return emptySet()
        @Suppress("DEPRECATION")
        val signatures = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val signing = info.signingInfo ?: return emptySet()
            if (signing.hasMultipleSigners()) signing.apkContentsSigners else signing.signingCertificateHistory
        } else {
            info.signatures
        }
        signatures?.map { signature ->
            MessageDigest.getInstance("SHA-256").digest(signature.toByteArray())
                .joinToString("") { "%02x".format(it) }
        }?.toSet().orEmpty()
    }.getOrDefault(emptySet())
}
