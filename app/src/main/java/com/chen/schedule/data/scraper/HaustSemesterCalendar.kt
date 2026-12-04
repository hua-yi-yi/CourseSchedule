package com.chen.schedule.data.scraper

import com.chen.schedule.domain.model.Semester
import org.jsoup.Jsoup
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters

internal data class HaustTeachingWeek(val number: Int, val checkedAt: Instant)

internal object HaustSemesterCalendar {
    private val schoolZone = ZoneId.of("Asia/Shanghai")
    private val semesterName = Regex("""(\d{4})\s*[-–—－]\s*(\d{4})\s*学年\s*第?([12一二])\s*学期""")

    // Official fallback when the EAMS homepage omits the current teaching week.
    // https://jwc.haust.edu.cn/rddh/xlap.htm
    private val firstMondays = mapOf(
        (2025 to 1) to LocalDate.of(2025, 9, 1),
        (2025 to 2) to LocalDate.of(2026, 3, 2),
        (2026 to 1) to LocalDate.of(2026, 8, 31),
        (2026 to 2) to LocalDate.of(2027, 2, 22)
    )

    fun resolve(
        name: String,
        html: String,
        zone: ZoneId = ZoneId.systemDefault(),
        reportedWeeks: Int = 0,
        teachingWeek: HaustTeachingWeek? = null
    ): Semester {
        val term = semesterName.matchEntire(name.trim()) ?: error("教务页面尚未显示学期名称，请重试")
        val year = term.groupValues[1].toInt()
        val nextYear = term.groupValues[2].toInt()
        require(nextYear == year + 1) { "教务学年格式有误" }
        val number = if (term.groupValues[3] in listOf("1", "一")) 1 else 2
        val termLabel = if (number == 1) "一" else "二"
        val displayName = "$year-${nextYear}学年第${termLabel}学期"
        val options = Jsoup.parse(html).select("#startWeek option[value]")
            .mapNotNull { it.attr("value").toIntOrNull() }.filter { it > 0 }
        val totalWeeks = if (options.isEmpty()) reportedWeeks else
            options.size.takeIf { options == (1..it).toList() } ?: 0
        require(totalWeeks in 1..53) {
            "教务页面尚未显示完整教学周，请重试"
        }
        val publishedStart = firstMondays[year to number]
        val observedStart = teachingWeek?.takeIf { it.number in 1..totalWeeks }
            ?.let { week ->
                week.checkedAt.atZone(schoolZone).toLocalDate()
                    .with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
                    .minusWeeks(week.number.toLong() - 1)
            }
            ?.takeIf { start ->
                // The homepage reports the current term even if the course page selects a different one.
                val matchesTerm = if (number == 1) {
                    start.year == year && start.monthValue in 8..10
                } else {
                    start.year == nextYear && start.monthValue in 2..4
                }
                matchesTerm && (publishedStart == null || start == publishedStart)
            }
        val start = observedStart ?: publishedStart
            ?: error("教务页面未提供可用的当前教学周，且暂未收录 $displayName 的官方校历，可通过初始设置向导配置")
        return Semester(
            name = displayName,
            startDate = start.atStartOfDay(zone).toInstant().toEpochMilli(),
            totalWeeks = totalWeeks,
            isCurrent = false
        )
    }
}
