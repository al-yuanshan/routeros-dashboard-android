package com.yuanshan.core.utils

/**
 * 格式化工具类
 */
object FormatUtils {

    /**
     * 格式化运行时间 - 只显示天数
     * 支持多种格式：
     * - "1w2d3h4m5s" (RouterOS 格式)
     * - "1:03:12.08" (SNMP TimeTicks 格式，天:小时:分钟.秒)
     */
    fun formatUptime(uptime: String): String {
        // 尝试解析 "天:小时:分钟.秒" 格式 (如 "1:03:12.08")
        if (uptime.contains(":")) {
            return try {
                val parts = uptime.split(":")
                if (parts.size >= 2) {
                    val days = parts[0].toIntOrNull() ?: 0
                    val hours = parts[1].toIntOrNull() ?: 0

                    if (days > 0) {
                        "${days}天${hours}小时"
                    } else {
                        "${hours}小时"
                    }
                } else {
                    uptime
                }
            } catch (e: Exception) {
                uptime
            }
        }

        // 原有的 RouterOS 格式解析 (1w2d3h4m5s)
        var totalDays = 0

        // 提取周数
        val weekRegex = """(\d+)w""".toRegex()
        weekRegex.find(uptime)?.let { match ->
            val weeks = match.groupValues[1].toIntOrNull() ?: 0
            totalDays += weeks * 7
        }

        // 提取天数
        val dayRegex = """(\d+)d""".toRegex()
        dayRegex.find(uptime)?.let { match ->
            val days = match.groupValues[1].toIntOrNull() ?: 0
            totalDays += days
        }

        return if (totalDays > 0) {
            "${totalDays}天"
        } else {
            // 如果没有天数，尝试提取小时数
            val hourRegex = """(\d+)h""".toRegex()
            hourRegex.find(uptime)?.let { match ->
                val hours = match.groupValues[1].toIntOrNull() ?: 0
                return "${hours}小时"
            }
            uptime
        }
    }

    /**
     * 只保留版本号本体，去掉 "(stable)" 这类括号后缀。
     */
    fun formatVersion(versionRaw: String?): String {
        val v = versionRaw?.trim().orEmpty()
        if (v.isEmpty()) return ""

        // 去掉括号后缀："7.14.3 (stable)" -> "7.14.3"
        val withoutParen = v.substringBefore('(').trim()

        // 兜底：如果出现异常空白，压成单空格
        return withoutParen.replace(Regex("\\s+"), " ")
    }
}
