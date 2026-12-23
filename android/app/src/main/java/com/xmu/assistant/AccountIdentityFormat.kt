package com.xmu.assistant

/** 学期码文案（学号全应用直接显示完整值，不再做任何掩码/缩写）。 */

/**
 * 学期码转完整文案。
 *
 * - `20261` / `20262` → `2026-2027学年第一学期` / `2026-2027学年第二学期`
 * - `2026-2027-1` / `2026-2027-2` 同口径
 * - 其它值原样返回，不猜学期。
 */
internal fun formatTermLabel(code: String): String {
    val raw = code.trim()
    if (raw.isBlank()) return ""
    val compact = Regex("^(\\d{4})([12])$").matchEntire(raw)
    if (compact != null) {
        val year = compact.groupValues[1].toInt()
        val term = compact.groupValues[2]
        return "$year-${year + 1}学年${termName(term)}"
    }
    val expanded = Regex("^(\\d{4})-(\\d{4})-([12])$").matchEntire(raw)
    if (expanded != null) {
        val start = expanded.groupValues[1]
        val end = expanded.groupValues[2]
        return "$start-${end}学年${termName(expanded.groupValues[3])}"
    }
    return raw
}

private fun termName(term: String): String = if (term == "1") "第一学期" else "第二学期"
