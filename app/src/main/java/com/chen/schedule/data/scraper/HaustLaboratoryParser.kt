package com.chen.schedule.data.scraper

import com.chen.schedule.domain.model.Course
import com.chen.schedule.domain.model.WeekType
import org.jsoup.nodes.Element
import java.text.Normalizer

internal object HaustLaboratoryParser {
    private val projectHeaders = listOf("实验项目", "实验名称", "项目名称")
    private val timeHeaders = listOf("实验时间", "上课时间", "排课时间", "时间", "实验安排")
    private val weekdayHeaders = listOf("星期", "实验星期", "上课星期")
    private val periodHeaders = listOf("节次", "实验节次", "上课节次")
    private val weekHeaders = listOf("周次", "实验周次", "上课周次", "起止周")
    private val courseHeaders = listOf("实验课程", "课程名称", "所属课程", "课程")
    private val roomHeaders = listOf("实验地点", "实验室", "上课地点", "地点", "教室")
    private val teacherHeaders = listOf("指导教师", "实验教师", "任课教师", "教师")
    private val weekday = Regex("""(?:星期|周)?([一二三四五六日天1-7])""")
    private val time = Regex("""(?:星期|周)([一二三四五六日天1-7])[\s,:：]*(?:\[([^]]+)]|\(([^)]+)\)|第?\s*([\d,\s\-–—~至、]+)节)""")
    private val range = Regex("""(\d+)(?:\s*[-–—~至]\s*(\d+))?""")

    private fun rows(table: Element) = table.select("tr").filter { it.closest("table") === table }

    private fun headers(table: Element): List<String> =
        rows(table).firstOrNull()?.children()?.map { it.text().replace(" ", "") }.orEmpty()

    fun isLaboratoryTable(table: Element): Boolean {
        val headers = headers(table)
        return headers.any { it in projectHeaders } &&
            headers.any { it in weekHeaders || it in timeHeaders || it in periodHeaders }
    }

    fun parse(table: Element): List<Course> {
        val headers = headers(table)
        val carried = mutableMapOf<Int, Pair<Element, Int>>()
        return rows(table).drop(1).flatMap { row ->
            val cells = mutableMapOf<Int, Element>()
            carried.toMap().forEach { (column, span) ->
                cells[column] = span.first
                if (span.second == 1) carried.remove(column)
                else carried[column] = span.first to (span.second - 1)
            }
            var column = 0
            for (cell in row.children()) {
                while (column in cells) column++
                val width = cell.attr("colspan").toIntOrNull()?.coerceIn(1, headers.size) ?: 1
                val height = cell.attr("rowspan").toIntOrNull()?.coerceAtLeast(1) ?: 1
                repeat(width) {
                    cells[column] = cell
                    if (height > 1) carried[column] = cell to (height - 1)
                    column++
                }
            }
            fun field(names: List<String>): String = names.firstNotNullOfOrNull { name ->
                cells[headers.indexOf(name)]?.wholeText()?.trim()?.takeIf(String::isNotEmpty)
            }.orEmpty()

            val project = field(projectHeaders)
            val subject = field(courseHeaders).replace(Regex("""^\[[^]]+]\s*"""), "")
            val name = when {
                project.isBlank() -> subject
                subject.isBlank() || project.contains(subject) -> project
                else -> listOf(subject, project).joinToString(" · ")
            }
            if (name.isBlank()) return@flatMap emptyList()
            val weeks = normalize(field(weekHeaders))
            val schedule = normalize(field(timeHeaders)).ifBlank { weeks }
            val teacher = field(teacherHeaders)
            val room = field(roomHeaders).lines().map(String::trim).filter(String::isNotEmpty).joinToString(" / ")
            val result = mutableListOf<Course>()
            fun append(weekText: String, day: Int, periods: String) {
                val slots = numberRanges(periods)
                if (day !in 1..7 || slots.isEmpty()) return
                val weekType = when {
                    '单' in weekText && '双' !in weekText -> WeekType.ODD
                    '双' in weekText && '单' !in weekText -> WeekType.EVEN
                    else -> WeekType.ALL
                }
                val cleanedWeeks = weekText.replace(Regex("""[单双第周]"""), "")
                for (week in numberRanges(cleanedWeeks)) {
                    for (slot in slots) {
                        result += Course(
                            name = name, teacher = teacher, classroom = room, dayOfWeek = day,
                            startSlot = slot.first, endSlot = slot.last,
                            startWeek = week.first, endWeek = week.last, weekType = weekType,
                            note = "教务实验安排"
                        )
                    }
                }
            }

            val day = weekday.matchEntire(normalize(field(weekdayHeaders)))?.groupValues?.get(1)
            if (day != null) append(weeks, dayNumber(day), normalize(field(periodHeaders)))
            for (part in schedule.split('\n', ';')) {
                val match = time.find(part) ?: continue
                val prefix = part.substring(0, match.range.first).trim().trimEnd(',', '、')
                val periodText = match.groupValues.drop(2).firstOrNull { it.isNotBlank() } ?: continue
                append(prefix.ifBlank { weeks }, dayNumber(match.groupValues[1]), periodText)
            }
            result.distinct()
        }
    }

    private fun normalize(text: String): String = Normalizer.normalize(text, Normalizer.Form.NFKC).trim()

    private fun dayNumber(text: String): Int = text.toIntOrNull()
        ?: ("一二三四五六日".indexOf(text.replace("天", "日")) + 1)

    private fun numberRanges(text: String): List<IntRange> {
        val clean = text.replace(Regex("""[\[\]()第节]"""), "").trim()
        if (!Regex("""[\d\s,\-–—~至、]+""").matches(clean)) return emptyList()
        return range.findAll(clean).mapNotNull { token ->
            val from = token.groupValues[1].toIntOrNull() ?: return@mapNotNull null
            val to = token.groupValues[2].toIntOrNull() ?: from
            (from..to).takeIf { from in 1..53 && to in from..53 }
        }.toList()
    }
}
