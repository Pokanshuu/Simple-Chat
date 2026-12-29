package com.simplechat.app.data

import com.simplechat.core.TimeContextNotePieces
import com.simplechat.core.timeContextBuildNote
import com.simplechat.core.timeContextDateInstruction
import com.simplechat.core.timeContextIsTrustworthy
import com.simplechat.core.timeContextSpanLabel
import java.time.DateTimeException
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale

/**
 * 时间上下文（docs/43 §53.5）。
 *
 * 每轮请求时由客户端现算的一小段文本，告诉模型"现在是什么时候、距离上一条消息多久"。
 * **不是工具调用、不落库、不写进系统提示词**：它作为尾部注记紧邻最新 user 消息，
 * 这样系统提示词的前缀缓存逐字节稳定，失效点最多落在最后一段对话上。
 *
 * 规则（可信性、相对跨度分档、整段注记组装、权威声明、只含日期锚点）已迁入
 * Rust `chat_runtime::time_context`（经 UniFFI）；Kotlin 只负责把设备时钟 + IANA 时区解析成
 * 本地化片段（日期/星期/时刻/时区偏移/会话起始日）。单测见 `TimeContextTest`。
 */
data class TimeFacts(
    /** 本轮时间基准：**开始流式时**捕获一次，同一轮内的多次请求复用。 */
    val nowMillis: Long,
    /** 本机 IANA 时区。 */
    val zone: ZoneId,
    /** 界面语言是否中文 —— 决定星期与句式。 */
    val cjk: Boolean,
    /** 上一条已完成消息的时间；null / 不可信时省略相对间隔句。 */
    val lastMessageAtMillis: Long? = null,
    /** 本会话创建时间；null / 不可信时省略会话跨度句。 */
    val conversationStartMillis: Long? = null,
)

object TimeContext {

    internal const val CLOCK_TOLERANCE = 5 * 60_000L
    internal const val MIN_CONVERSATION_SPAN = 2 * 24 * 60 * 60_000L

    private val DATE: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd", Locale.ROOT)

    /** 时间戳是否可信：非 0、不晚于现在（含 5 分钟容差）。 */
    fun isTrustworthy(millis: Long?, nowMillis: Long): Boolean =
        timeContextIsTrustworthy(millis ?: 0L, nowMillis)

    /** 相对跨度文案（约 3 分钟 / 约 2 小时 / 约 8 天）；负数返回 null。 */
    fun spanLabel(deltaMillis: Long, cjk: Boolean): String? =
        timeContextSpanLabel(deltaMillis, cjk)

    /** 生成尾部注记（规则与组装在 Rust；此处只解析本地化时间片段）。 */
    fun buildNote(
        facts: TimeFacts,
        includeDate: Boolean = true,
        includeWeekday: Boolean = true,
    ): String {
        val now = nowAt(facts) ?: return ""
        val date = now.toLocalDate().format(DATE)
        val time = "%02d:%02d".format(Locale.ROOT, now.hour, now.minute)
        val zoneId = facts.zone.id
        val offset = offsetLabel(now)
        val startDate = facts.conversationStartMillis
            ?.takeIf { start ->
                isTrustworthy(start, facts.nowMillis) &&
                    facts.nowMillis - start >= MIN_CONVERSATION_SPAN
            }
            ?.let { start ->
                runCatching {
                    Instant.ofEpochMilli(start).atZone(facts.zone).toLocalDate().format(DATE)
                }.getOrNull()
            }
            .orEmpty()
        return timeContextBuildNote(
            TimeContextNotePieces(
                cjk = facts.cjk,
                nowMillis = facts.nowMillis,
                lastMessageAtMillis = facts.lastMessageAtMillis ?: -1L,
                conversationStartMillis = facts.conversationStartMillis ?: -1L,
                date = date,
                weekdayCjk = weekday(now, cjk = true),
                weekdayEn = weekday(now, cjk = false),
                timeHhmm = time,
                zoneId = zoneId,
                offsetLabel = offset,
                startDate = startDate,
                includeDate = includeDate,
                includeWeekday = includeWeekday,
            ),
        )
    }

    /** 只含日期的锚点句（时间感知关闭时的兜底，仍只进请求尾部）。 */
    fun dateInstruction(date: LocalDate): String =
        timeContextDateInstruction(date.format(DATE))

    /** 本轮注记：优先完整时间上下文；拿不到（关闭/时钟不可信）时退回日期锚点句。 */
    fun tailNote(
        facts: TimeFacts?,
        today: LocalDate,
        includeDate: Boolean = true,
        includeWeekday: Boolean = true,
        dateFromReminder: Boolean = false,
    ): String {
        val note = facts?.let { buildNote(it, includeDate = includeDate, includeWeekday = includeWeekday) }.orEmpty()
        if (note.isNotBlank() || dateFromReminder) return note
        return dateInstruction(today)
    }

    private fun nowAt(facts: TimeFacts): ZonedDateTime? = try {
        Instant.ofEpochMilli(facts.nowMillis).atZone(facts.zone)
    } catch (_: DateTimeException) {
        null
    }

    private fun offsetLabel(now: ZonedDateTime): String {
        val id = now.offset.id // "+08:00" / "Z"
        return if (id == "Z") "UTC+00:00" else "UTC$id"
    }

    private fun weekday(now: ZonedDateTime, cjk: Boolean): String = now.dayOfWeek.getDisplayName(
        TextStyle.FULL,
        if (cjk) Locale.SIMPLIFIED_CHINESE else Locale.ENGLISH,
    )
}
