package com.example.domain.parser

import com.example.domain.model.CapturedField
import com.example.domain.model.FieldMapping

/**
 * Matches on-screen editable field metadata against editable FieldMapping rules.
 * Always chooses the LONGEST matching keyword across ALL mappings so e.g.
 * "Enter your user name" matches "user name" (Login) instead of "name" (First name).
 */
object FieldMatcher {

    data class FieldMetadata(
        val hint: String = "",
        val label: String = "",
        val headingAbove: String = "",
        val contentDescription: String = "",
        val viewIdName: String = ""
    ) {
        fun candidateTexts(): List<String> = listOf(
            hint,
            label,
            headingAbove,
            contentDescription,
            viewIdName
        ).map { MonospaceParser.normalize(it) }
            .filter { it.isNotEmpty() }
    }

    data class MatchResult(
        val mappingId: String,
        val capturedField: CapturedField,
        val matchedKeywordLength: Int = 0
    )

    private data class CandidateMatch(
        val result: MatchResult,
        val isExact: Boolean,
        val keywordLength: Int
    )

    fun findMatch(
        metadata: FieldMetadata,
        capturedFields: List<CapturedField>,
        mappings: List<FieldMapping>
    ): MatchResult? {
        val candidates = metadata.candidateTexts()
        if (candidates.isEmpty() || capturedFields.isEmpty() || mappings.isEmpty()) return null

        val matches = mutableListOf<CandidateMatch>()

        // Evaluate EVERY mapping and collect ALL exact & word-boundary matches.
        for (mapping in mappings) {
            val capturedValue = findCapturedForMapping(mapping, capturedFields) ?: continue
            val keywords = mapping.screenKeywords
                .map { MonospaceParser.normalize(it) }
                .filter { it.isNotEmpty() }

            for (keyword in keywords) {
                for (candidate in candidates) {
                    if (candidate == keyword) {
                        matches.add(
                            CandidateMatch(
                                result = MatchResult(
                                    mappingId = mapping.id,
                                    capturedField = capturedValue,
                                    matchedKeywordLength = keyword.length
                                ),
                                isExact = true,
                                keywordLength = keyword.length
                            )
                        )
                    } else if (keyword.length >= 2 &&
                        Regex("(^|\\s)${Regex.escape(keyword)}(\\s|$)").containsMatchIn(candidate)
                    ) {
                        matches.add(
                            CandidateMatch(
                                result = MatchResult(
                                    mappingId = mapping.id,
                                    capturedField = capturedValue,
                                    matchedKeywordLength = keyword.length
                                ),
                                isExact = false,
                                keywordLength = keyword.length
                            )
                        )
                    }
                }
            }
        }

        // Prefer longest matching keyword across ALL mappings; break ties by exact match.
        val best = matches.maxWithOrNull(
            compareBy<CandidateMatch> { it.keywordLength }.thenBy { it.isExact }
        )
        if (best != null) return best.result

        // Fallback: direct match when bot label itself matches screen field text (longest wins).
        var bestDirect: CandidateMatch? = null
        for (field in capturedFields) {
            if (field.isRollNumber) continue
            val normalizedBotLabel = MonospaceParser.normalize(field.label)
            if (normalizedBotLabel.length < 2) continue
            for (candidate in candidates) {
                val exact = candidate == normalizedBotLabel
                val boundary = !exact && normalizedBotLabel.length >= 3 &&
                    Regex("(^|\\s)${Regex.escape(normalizedBotLabel)}(\\s|$)").containsMatchIn(candidate)
                if (exact || boundary) {
                    val candidateMatch = CandidateMatch(
                        result = MatchResult(
                            mappingId = "direct_$normalizedBotLabel",
                            capturedField = field,
                            matchedKeywordLength = normalizedBotLabel.length
                        ),
                        isExact = exact,
                        keywordLength = normalizedBotLabel.length
                    )
                    if (bestDirect == null ||
                        candidateMatch.keywordLength > bestDirect.keywordLength ||
                        (candidateMatch.keywordLength == bestDirect.keywordLength && candidateMatch.isExact && !bestDirect.isExact)
                    ) {
                        bestDirect = candidateMatch
                    }
                }
            }
        }

        return bestDirect?.result
    }

    private fun findCapturedForMapping(
        mapping: FieldMapping,
        capturedFields: List<CapturedField>
    ): CapturedField? {
        val target = MonospaceParser.normalize(mapping.botLabel)
        if (target.isEmpty()) return null
        val targetRegex = Regex("(^|\\s)${Regex.escape(target)}(\\s|$)")
        return capturedFields.firstOrNull { MonospaceParser.normalize(it.label) == target }
            ?: capturedFields
                .filter {
                    val fieldLabel = MonospaceParser.normalize(it.label)
                    fieldLabel.isNotEmpty() && (
                        targetRegex.containsMatchIn(fieldLabel) ||
                            Regex("(^|\\s)${Regex.escape(fieldLabel)}(\\s|$)").containsMatchIn(target)
                        )
                }
                .maxByOrNull { MonospaceParser.normalize(it.label).length }
    }
}
