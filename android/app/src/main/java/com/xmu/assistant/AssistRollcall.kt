package com.xmu.assistant

import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.UUID

/**
 * 协助签到：用本地已保存账号临时登 CAS 拿一份 cookie，只用这份 cookie 提交一次签到，
 * 不改 App 当前登录态、不写 cookieHeader、不切 sessionEpoch、不动监控服务。
 *
 * 数字签到沿用当前成功页的四位码尝试一次；雷达签到按已保存的课程坐标或当前位置提交一次。
 * deviceId 按学号做 UUIDv5 派生（同一账号固定、不同账号不同），不走随机 UUID。
 */

private val ASSIST_NAMESPACE: UUID = UUID.fromString("6ba7b811-9dad-11d1-80b4-00c04fd430c8")

/** RFC 4122 version 5：SHA-1(namespace bytes + name)，再置 version/variant 位。 */
internal fun uuidV5(name: String, namespace: UUID = ASSIST_NAMESPACE): UUID {
    val ns = ByteBuffer.allocate(16)
        .putLong(namespace.mostSignificantBits)
        .putLong(namespace.leastSignificantBits)
        .array()
    val digest = MessageDigest.getInstance("SHA-1")
        .digest(ns + name.toByteArray(StandardCharsets.UTF_8))
    val bytes = digest.copyOf(16)
    bytes[6] = ((bytes[6].toInt() and 0x0f) or 0x50).toByte()
    bytes[8] = ((bytes[8].toInt() and 0x3f) or 0x80).toByte()
    val buffer = ByteBuffer.wrap(bytes)
    return UUID(buffer.long, buffer.long)
}

internal data class AssistSubmitResult(val ok: Boolean, val reason: String)

/**
 * 一次协助提交。需在 IO 线程调用。
 * [secret] 来自本地已保存账号列表，只在本次调用内使用，不落盘、不写日志、不传给网页脚本。
 */
internal fun submitAssistRollcall(
    account: String,
    secret: String,
    rollcallId: String,
    mode: String,
    arg: String,
    coordinate: RadarCoordinate? = null,
): AssistSubmitResult {
    if (account.isBlank() || secret.isBlank() || rollcallId.isBlank()) {
        return AssistSubmitResult(false, "缺少协助账号或签到信息")
    }
    val cookie = try {
        TronclassLogin().login(account, secret).cookieHeader
    } catch (e: Exception) {
        return AssistSubmitResult(false, "协助账号登录失败：${friendlyMessage(e)}")
    }
    if (cookie.isBlank()) return AssistSubmitResult(false, "协助账号登录未拿到会话")
    val deviceId = uuidV5("xmu-assist:$account").toString()
    val engine = RollcallEngine(cookie, deviceIdProvider = { deviceId })
    return try {
        when (mode) {
            "number" -> engine.answerNumberWithCode(rollcallId, arg)
            "radar" -> {
                val target = coordinate
                    ?: return AssistSubmitResult(false, "没有可用的签到位置")
                engine.answerRadarAt(rollcallId, target)
            }
            else -> return AssistSubmitResult(false, "不支持的协助签到类型")
        }
        AssistSubmitResult(true, "")
    } catch (e: RollcallAnswerRejectedException) {
        AssistSubmitResult(false, "平台拒绝：${e.message.orEmpty()}")
    } catch (e: Exception) {
        AssistSubmitResult(false, "协助提交失败：${friendlyMessage(e)}")
    }
}
