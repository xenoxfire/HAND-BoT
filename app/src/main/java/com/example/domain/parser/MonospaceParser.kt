package com.example.domain.parser

import com.example.domain.model.CapturedField
import com.example.domain.model.FieldMapping

data class MonospaceSpan(
    val offset: Int,
    val length: Int
)

/**
 * Extracts ONLY monospace spans (TDLib Code, Pre, PreCode entities) and pairs each value
 * with the label immediately preceding it (e.g. "First name: `Anjali rajput`").
 */
object MonospaceParser {

    private val ROLL_NUMBER_REGEX = Regex("^\\d{2,10}$")
    private val LABEL_CLEANUP_REGEX = Regex("^[^\\p{L}\\p{M}\\p{N}]+|[:\\-–—=\\s]+$")

    /**
     * Parses monospace spans into CapturedField entries.
     * By default, values are treated as normal fields (isRollNumber = false) so numeric passwords
     * or other labelled numbers are never hijacked as roll numbers. Pass allowRollNumberDetection = true
     * only when specifically extracting roll numbers from 🔍/📬 replies.
     */
    fun parse(
        fullText: String,
        monospaceSpans: List<MonospaceSpan>,
        allowRollNumberDetection: Boolean = false
    ): List<CapturedField> {
        if (fullText.isEmpty() || monospaceSpans.isEmpty()) return emptyList()

        val sorted = monospaceSpans
            .filter { it.offset >= 0 && it.length > 0 && it.offset < fullText.length }
            .sortedBy { it.offset }

        val results = mutableListOf<CapturedField>()
        var previousEnd = 0

        for (span in sorted) {
            val end = (span.offset + span.length).coerceAtMost(fullText.length)
            val rawValue = fullText.substring(span.offset, end).trim()
            if (rawValue.isEmpty()) {
                previousEnd = maxOf(previousEnd, end)
                continue
            }

            val prefix = if (span.offset > previousEnd) {
                fullText.substring(previousEnd, span.offset)
            } else {
                ""
            }
            val label = extractLabel(prefix)
            val isRoll = allowRollNumberDetection && isRollNumber(rawValue)

            results.add(
                CapturedField(
                    label = if (label.isNotBlank()) label else if (isRoll) "Roll number" else "Value ${results.size + 1}",
                    value = rawValue,
                    isRollNumber = isRoll
                )
            )
            previousEnd = maxOf(previousEnd, end)
        }
        return results
    }

    /**
     * Returns only roll-number monospace values (digits only, 2 to 10 digits long).
     */
    fun extractRollNumber(fields: List<CapturedField>): String? {
        return fields.firstOrNull { isRollNumber(it.value) }?.value
    }

    fun isRollNumber(value: String): Boolean {
        return ROLL_NUMBER_REGEX.matches(value.trim())
    }

    private fun extractLabel(prefix: String): String {
        val trimmedLines = prefix
            .split('\n')
            .map { it.trim() }
            .filter { it.isNotEmpty() }

        val candidate = trimmedLines.lastOrNull() ?: return ""
        val colonIndex = candidate.lastIndexOf(':')
        val rawLabel = if (colonIndex >= 0) {
            candidate.substring(0, colonIndex)
        } else {
            candidate
        }

        // Remove leading bullet symbols/emojis/punctuation and trailing separators.
        val cleaned = rawLabel
            .replace(LABEL_CLEANUP_REGEX, "")
            .trim()

        // Keep label concise if the bot put a full sentence before the colon.
        return if (cleaned.length > 40) {
            cleaned.split(Regex("\\s+")).takeLast(3).joinToString(" ")
        } else {
            cleaned
        }
    }

    /**
     * Parses a markdown-backtick preview string for the in-app Mapping tester.
     */
    fun parseBacktickPreview(
        sample: String,
        allowRollNumberDetection: Boolean = false
    ): List<CapturedField> {
        val spans = mutableListOf<MonospaceSpan>()
        val cleanText = StringBuilder()
        var index = 0
        while (index < sample.length) {
            if (sample[index] == '`') {
                val close = sample.indexOf('`', index + 1)
                if (close > index + 1) {
                    val value = sample.substring(index + 1, close)
                    val offset = cleanText.length
                    cleanText.append(value)
                    spans.add(MonospaceSpan(offset = offset, length = value.length))
                    index = close + 1
                    continue
                }
            }
            cleanText.append(sample[index])
            index++
        }
        return parse(cleanText.toString(), spans, allowRollNumberDetection = allowRollNumberDetection)
    }

    fun matchFieldMapping(label: String, mappings: List<FieldMapping>): FieldMapping? {
        val normalizedLabel = normalize(label)
        if (normalizedLabel.isEmpty()) return null
        val labelRegex = Regex("(^|\\s)${Regex.escape(normalizedLabel)}(\\s|$)")
        return mappings.firstOrNull { normalize(it.botLabel) == normalizedLabel }
            ?: mappings
                .filter {
                    val mapped = normalize(it.botLabel)
                    mapped.isNotEmpty() && (
                        labelRegex.containsMatchIn(mapped) ||
                            Regex("(^|\\s)${Regex.escape(mapped)}(\\s|$)").containsMatchIn(normalizedLabel)
                        )
                }
                .maxByOrNull { normalize(it.botLabel).length }
    }

    internal fun normalize(value: String): String {
        return value
            .lowercase()
            .replace(Regex("[^\\p{L}\\p{M}\\p{N}\\s]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
    }
}
