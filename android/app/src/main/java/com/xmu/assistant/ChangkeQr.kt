package com.xmu.assistant

import android.net.Uri
import org.json.JSONObject

/**
 * 畅课签到二维码解析。
 *
 * 二维码不是一个直白的网址：老师端把它压成 `https://lnt.xmu.edu.cn/j?p=<编码串>`，
 * 编码串用 `!` 分隔字段、`~` 分隔键值，键名只写「下标 36 进制」，值里再按首字符
 * 分别表示布尔、数字、转义。这套规则照搬上游 wilinz/tronclass_plus 的
 * `parseSignQrCode`（lib/data/util/changke.dart），字段顺序与映射表必须逐字对齐，
 * 否则解出来的 rollcallId / data 是错的，提交上去服务端直接拒。
 *
 * 二维码也可能带 `_p=<JSON>` 的明文形式，优先按 JSON 读。
 */
internal object ChangkeQr {

    /** 控制字符，上游用它们当类型标记与转义符，不能用可见字符代替。 */
    private const val NA = '\u001A' // 26：布尔与特殊枚举的前缀
    private const val TA = '\u001E' // 30：值里的 `!` 转义
    private const val EA = '\u001F' // 31：值里的 `~` 转义
    private const val RA = '\u0010' // 16：数字前缀

    /** 下标 → 键名。顺序就是协议的一部分，不能重排。 */
    private val KEY_ORDER = listOf(
        "courseId",
        "activityId",
        "activityType",
        "data",
        "rollcallId",
        "groupSetId",
        "accessCode",
        "action",
        "enableGroupRollcall",
        "createUser",
        "joinCourse",
    )

    private val SPECIAL_ORDER = listOf("classroom-exam", "feedback", "vote")

    /** 36 进制键码 → 键名。 */
    private val KEY_BY_CODE: Map<String, String> =
        KEY_ORDER.mapIndexed { index, name -> toBase36(index) to name }.toMap()

    /** `NA + (index+2)` 的 36 进制 → 枚举名。 */
    private val SPECIAL_BY_CODE: Map<String, String> =
        SPECIAL_ORDER.mapIndexed { index, name -> (NA + toBase36(index + 2)) to name }.toMap()

    /** 解析结果：提交扫码签到需要的两个字段。 */
    data class SignData(val rollcallId: String, val data: String)

    /**
     * 从扫码原文解出 rollcallId 与 data；不是签到码就返回 null。
     * [apiUrl] 用于把相对路径 `/j?p=...` 补成完整网址。
     */
    fun parse(raw: String, apiUrl: String): SignData? {
        var text = raw.trim()
        if (text.isEmpty()) return null
        if (text.contains("/j?p=") && !text.startsWith("http")) text = apiUrl + text
        if (!text.startsWith("http")) return null

        val uri = runCatching { Uri.parse(text) }.getOrNull() ?: return null
        val path = uri.path ?: return null
        // 只认这两个入口路径，别把普通网页误当签到码去提交。
        if (path != "/j" && path != "/scanner-jumper") return null

        val fields = runCatching {
            val json = uri.getQueryParameter("_p")
            if (json != null) jsonToMap(JSONObject(json)) else {
                val encoded = uri.getQueryParameter("p")
                if (encoded != null) parseSignQrCode(encoded) else null
            }
        }.getOrNull() ?: return null

        val rollcallId = fields["rollcallId"]?.toString()?.takeIf { it.isNotBlank() && it != "null" }
            ?: return null
        val data = fields["data"]?.toString() ?: return null
        return SignData(rollcallId, data)
    }

    private fun jsonToMap(json: JSONObject): Map<String, Any?> {
        val map = mutableMapOf<String, Any?>()
        json.keys().forEach { key -> map[key] = json.opt(key) }
        return map
    }

    /** 上游 parseSignQrCode 的等价实现。 */
    internal fun parseSignQrCode(encoded: String): Map<String, Any?> {
        val result = mutableMapOf<String, Any?>()
        if (encoded.isEmpty()) return result
        encoded.split("!").filter { it.isNotEmpty() }.forEach { part ->
            val pieces = part.split("~")
            if (pieces.size >= 2) {
                val code = pieces[0]
                // 值里可能自带 `~`（已转义成 EA），所以除首段外全部拼回去。
                val raw = pieces.subList(1, pieces.size).joinToString("~")
                val key = KEY_BY_CODE[code] ?: code
                result[key] = decodeValue(raw)
            }
        }
        return result
    }

    private fun decodeValue(raw: String): Any? = when {
        raw.startsWith(NA) -> when (raw) {
            "$NA" + "1" -> true
            "$NA" + "0" -> false
            else -> SPECIAL_BY_CODE[raw] ?: raw
        }
        raw.startsWith(RA) -> {
            val numbers = raw.substring(1).split(".").mapNotNull { it.toIntOrNull(36) }
            when {
                numbers.size > 1 -> "${numbers[0]}.${numbers[1]}"
                numbers.isNotEmpty() -> numbers[0]
                else -> raw
            }
        }
        else -> raw.replace(EA.toString(), "~").replace(TA.toString(), "!")
    }

    private fun toBase36(value: Int): String {
        if (value < 0) return "-" + toBase36(-value)
        if (value < 36) return DIGITS[value].toString()
        return toBase36(value / 36) + DIGITS[value % 36]
    }

    private const val DIGITS = "0123456789abcdefghijklmnopqrstuvwxyz"
}
