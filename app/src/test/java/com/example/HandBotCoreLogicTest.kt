package com.example

import com.example.data.telegram.BotReply
import com.example.data.telegram.ReplyWaiterRegistry
import com.example.data.telegram.TelegramClientManager
import com.example.domain.model.AppSettings
import com.example.domain.model.CapturedField
import com.example.domain.model.SessionRecordBuffer
import com.example.domain.parser.FieldMatcher
import com.example.domain.parser.MonospaceParser
import com.example.domain.parser.MonospaceSpan
import com.example.domain.totp.TotpGenerator
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HandBotCoreLogicTest {

    @Test
    fun totp_rfc6238_testVectorMatches() {
        // RFC 6238 Appendix B test secret "12345678901234567890" in Base32
        val base32 = "GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ"
        val result = TotpGenerator.generate(base32, timestampMillis = 59_000L)
        assertEquals("287082", result.code)
        assertEquals(1, result.remainingSeconds)
    }

    @Test
    fun totp_handlesSpacesAndLowercase() {
        val result = TotpGenerator.generate("gezd gnbv-gy3t qojq gezd gnbv gy3t qojq", timestampMillis = 59_000L)
        assertEquals("287082", result.code)
    }

    @Test(expected = IllegalArgumentException::class)
    fun totp_rejectsInvalidBase32() {
        TotpGenerator.generate("not-a-valid-key-999!")
    }

    // Bug #1: fast reply arriving before SendMessage returns must not be lost.
    @Test
    fun replyWaiterRegistry_capturesFastReplyArrivingBeforeSendCompletes() = runTest {
        val registry = ReplyWaiterRegistry()
        val chatId = 1001L
        val waiter = registry.registerWaiter(chatId)

        // Reply arrives immediately while SendMessage is still in flight.
        val fastReply = BotReply(
            messageId = 200L,
            chatId = chatId,
            rawText = "First name: Anjali",
            capturedFields = listOf(CapturedField("First name", "Anjali")),
            rollNumber = null,
            timestampMillis = 1_000L
        )
        registry.onIncomingReply(fastReply)

        // Now SendMessage returns its outgoing message ID (100L < 200L).
        registry.onCommandSent(waiter, sentMessageId = 100L)

        assertTrue(waiter.deferred.isCompleted)
        assertEquals(200L, waiter.deferred.await().messageId)
        assertEquals("Anjali", waiter.deferred.await().capturedFields.first().value)
    }

    // Bug #2: late reply with messageId <= sentMessageId must be rejected as stale.
    @Test
    fun replyWaiterRegistry_ignoresLateReplyOlderThanSentMessage() = runTest {
        val registry = ReplyWaiterRegistry()
        val chatId = 1002L
        val waiter = registry.registerWaiter(chatId)

        // A late reply from an earlier command arrives (id=95) before/after SendMessage returns (id=100).
        val staleReply = BotReply(
            messageId = 95L,
            chatId = chatId,
            rawText = "stale",
            capturedFields = emptyList(),
            rollNumber = null,
            timestampMillis = 900L
        )
        registry.onIncomingReply(staleReply)
        registry.onCommandSent(waiter, sentMessageId = 100L)
        assertFalse(waiter.deferred.isCompleted)

        // Another late reply with id == sentMessageId is still rejected.
        val equalReply = staleReply.copy(messageId = 100L, rawText = "equal")
        assertFalse(registry.onIncomingReply(equalReply))
        assertFalse(waiter.deferred.isCompleted)

        // Only a strictly newer reply (id=101 > 100) satisfies the waiter.
        val freshReply = staleReply.copy(messageId = 101L, rawText = "fresh")
        assertTrue(registry.onIncomingReply(freshReply))
        assertTrue(waiter.deferred.isCompleted)
        assertEquals("fresh", waiter.deferred.await().rawText)
    }

    @Test
    fun monospaceParser_extractsOnlyMonospaceWithLabels() {
        val text = "Ignore this header!\nFirst name: Anjali rajput\nLogin: anjaloirajvput3072\nExtra note ignored"
        val firstStart = text.indexOf("Anjali rajput")
        val loginStart = text.indexOf("anjaloirajvput3072")

        val fields = MonospaceParser.parse(
            text,
            listOf(
                MonospaceSpan(firstStart, "Anjali rajput".length),
                MonospaceSpan(loginStart, "anjaloirajvput3072".length)
            )
        )

        assertEquals(2, fields.size)
        assertEquals("First name", fields[0].label)
        assertEquals("Anjali rajput", fields[0].value)
        assertEquals("Login", fields[1].label)
        assertEquals("anjaloirajvput3072", fields[1].value)
        assertFalse(fields[0].isRollNumber)
    }

    // Bug #13: numeric passwords & labelled numbers in 🤖 replies stay normal fields and match their mapping.
    @Test
    fun monospaceParser_numericPasswordIsNormalFieldAndMatchesMapping() {
        val text = "First name: Anjali rajput\nPassword: 482910"
        val nameStart = text.indexOf("Anjali rajput")
        val passStart = text.indexOf("482910")

        // Default parse (used for 🤖 replies): allowRollNumberDetection = false.
        val fields = MonospaceParser.parse(
            text,
            listOf(
                MonospaceSpan(nameStart, "Anjali rajput".length),
                MonospaceSpan(passStart, "482910".length)
            )
        )

        assertEquals(2, fields.size)
        assertEquals("Password", fields[1].label)
        assertEquals("482910", fields[1].value)
        assertFalse("Numeric password must NOT be marked as roll number", fields[1].isRollNumber)

        val match = FieldMatcher.findMatch(
            FieldMatcher.FieldMetadata(hint = "Password"),
            fields,
            AppSettings.defaultFieldMappings()
        )
        assertNotNull(match)
        assertEquals("482910", match!!.capturedField.value)

        // 🔍 / 📬 can still explicitly detect 2-10 digit roll numbers.
        val rollFields = MonospaceParser.parse(
            fullText = "Roll: 482910",
            monospaceSpans = listOf(MonospaceSpan(6, 6)),
            allowRollNumberDetection = true
        )
        assertTrue(rollFields.first().isRollNumber)
        assertEquals("482910", MonospaceParser.extractRollNumber(rollFields))
    }

    @Test
    fun monospaceParser_extractsValidRollNumberOnly() {
        val text = "Status ok. Roll: 482910\nNote: 123456789012"
        val rollStart = text.indexOf("482910")
        val tooLongStart = text.indexOf("123456789012")
        val fields = MonospaceParser.parse(
            text,
            listOf(
                MonospaceSpan(rollStart, 6),
                MonospaceSpan(tooLongStart, 12)
            ),
            allowRollNumberDetection = true
        )
        assertEquals("482910", MonospaceParser.extractRollNumber(fields))
        assertTrue(MonospaceParser.isRollNumber("12"))
        assertTrue(MonospaceParser.isRollNumber("1234567890"))
        assertFalse(MonospaceParser.isRollNumber("1"))
        assertFalse(MonospaceParser.isRollNumber("12345678901"))
    }

    // Bug #12: "Enter your user name" must pick the longest matching keyword ("user name" -> Login), not "name".
    @Test
    fun fieldMatcher_picksLongestMatchingKeywordAcrossAllMappings() {
        val mappings = AppSettings.defaultFieldMappings()
        val captured = MonospaceParser.parseBacktickPreview(
            "First name: `Anjali rajput`\nLogin: `anjaloirajvput3072`\nPassword: `482910`"
        )

        val userMatch = FieldMatcher.findMatch(
            FieldMatcher.FieldMetadata(hint = "Enter your user name"),
            captured,
            mappings
        )
        assertNotNull(userMatch)
        assertEquals("anjaloirajvput3072", userMatch!!.capturedField.value)

        val fullNameMatch = FieldMatcher.findMatch(
            FieldMatcher.FieldMetadata(hint = "Enter your full name"),
            captured,
            mappings
        )
        assertNotNull(fullNameMatch)
        assertEquals("Anjali rajput", fullNameMatch!!.capturedField.value)

        val plainNameMatch = FieldMatcher.findMatch(
            FieldMatcher.FieldMetadata(hint = "Name"),
            captured,
            mappings
        )
        assertNotNull(plainNameMatch)
        assertEquals("Anjali rajput", plainNameMatch!!.capturedField.value)

        val unknownMatch = FieldMatcher.findMatch(
            FieldMatcher.FieldMetadata(hint = "Favorite color"),
            captured,
            mappings
        )
        assertNull(unknownMatch)
    }

    // Bug #16: record buffer preserves fields, roll number, and sent text across 🔍/📬 until ✅ or ❌.
    @Test
    fun sessionRecordBuffer_preservesAllFieldsUntilCleared() {
        val buffer = SessionRecordBuffer()

        // Step 1: 🤖 captures name, login, and numeric password.
        buffer.mergeFields(
            listOf(
                CapturedField("First name", "Anjali rajput"),
                CapturedField("Login", "anjaloirajvput3072"),
                CapturedField("Password", "482910")
            )
        )

        // Step 2: 🔍 / 📬 arrives with roll number (bubble clears visible chips, buffer is untouched).
        buffer.updateRollNumber("774411")

        // Step 3: 📨 sends clipboard text.
        buffer.updateSentClipboardText("OTP-9921")

        // Step 4: bot edits Password later via UpdateMessageContent.
        buffer.mergeFields(listOf(CapturedField("Password", "998877")))

        // Step 5: ✅ saves snapshot with everything preserved.
        val snapshot = buffer.snapshot()
        assertEquals(3, snapshot.fields.size)
        assertEquals("Anjali rajput", snapshot.fields.first { it.label == "First name" }.value)
        assertEquals("anjaloirajvput3072", snapshot.fields.first { it.label == "Login" }.value)
        assertEquals("998877", snapshot.fields.first { it.label == "Password" }.value)
        assertEquals("774411", snapshot.rollNumber)
        assertEquals("OTP-9921", snapshot.sentClipboardText)

        // Step 6: ❌ (or post-✅ cleanup) discards buffer completely.
        buffer.clear()
        assertTrue(buffer.snapshot().isEmpty)
    }

    @Test
    fun floodWaitParser_extractsSeconds() {
        assertEquals(42, TelegramClientManager.parseFloodWaitSeconds(429, "Too Many Requests: retry after 42"))
        assertEquals(120, TelegramClientManager.parseFloodWaitSeconds(420, "FLOOD_WAIT_120"))
        assertEquals(0, TelegramClientManager.parseFloodWaitSeconds(400, "Bad Request: invalid code"))
    }

    @Test
    fun unicodeAndBengaliLabels_preserveCombiningMarksAndAutoMatch() {
        val sample = "👤 নাম: `অঞ্জলি রাজপুত`\nপাসওয়ার্ড: `482910`"
        val fields = MonospaceParser.parseBacktickPreview(sample)
        assertEquals(2, fields.size)
        assertEquals("নাম", fields[0].label)
        assertEquals("অঞ্জলি রাজপুত", fields[0].value)
        assertEquals("পাসওয়ার্ড", fields[1].label)
        assertEquals("482910", fields[1].value)
        assertFalse(fields[1].isRollNumber)

        val mappings = listOf(
            com.example.domain.model.FieldMapping("bn_name", "নাম", listOf("আপনার নাম", "নাম")),
            com.example.domain.model.FieldMapping("bn_pass", "পাসওয়ার্ড", listOf("পাসওয়ার্ড দিন", "পাসওয়ার্ড"))
        )

        val nameMatch = FieldMatcher.findMatch(
            FieldMatcher.FieldMetadata(hint = "আপনার নাম লিখুন"),
            fields,
            mappings
        )
        assertNotNull(nameMatch)
        assertEquals("অঞ্জলি রাজপুত", nameMatch!!.capturedField.value)

        val passMatch = FieldMatcher.findMatch(
            FieldMatcher.FieldMetadata(label = "পাসওয়ার্ড"),
            fields,
            mappings
        )
        assertNotNull(passMatch)
        assertEquals("482910", passMatch!!.capturedField.value)
    }

    @Test
    fun fieldMatcher_directFallbackSupportsShortExactIdAndRejectsPartialSubstrings() {
        val fields = MonospaceParser.parseBacktickPreview("ID: `9981`\nEmail: `anjali@example.com`")
        val mappings = AppSettings.defaultFieldMappings()

        // Exact 2-char label "ID" should match exact screen field "ID".
        val exactId = FieldMatcher.findMatch(
            FieldMatcher.FieldMetadata(hint = "ID"),
            fields,
            mappings
        )
        assertNotNull(exactId)
        assertEquals("9981", exactId!!.capturedField.value)

        // Substring inside another word ("video" / "hidden") must NOT falsely match "ID".
        assertNull(
            FieldMatcher.findMatch(
                FieldMatcher.FieldMetadata(hint = "Video URL"),
                fields,
                mappings
            )
        )
        assertNull(
            FieldMatcher.findMatch(
                FieldMatcher.FieldMetadata(hint = "Hidden code"),
                fields,
                mappings
            )
        )

        // Direct fallback for unmapped 3+ char label "Email" inside a sentence.
        val emailMatch = FieldMatcher.findMatch(
            FieldMatcher.FieldMetadata(headingAbove = "Enter your email address"),
            fields,
            mappings
        )
        assertNotNull(emailMatch)
        assertEquals("anjali@example.com", emailMatch!!.capturedField.value)
    }

    @Test
    fun wordBoundarySafety_nameMappingDoesNotMatchUsernameLabel() {
        val mappings = listOf(
            com.example.domain.model.FieldMapping("m_name", "name", listOf("Name", "Full name"))
        )
        val captured = MonospaceParser.parseBacktickPreview("Username: `user99`")

        // "name" mapping must NOT accidentally grab "Username".
        val wrongMatch = FieldMatcher.findMatch(
            FieldMatcher.FieldMetadata(hint = "Full name"),
            captured,
            mappings
        )
        assertNull(wrongMatch)

        // Same word-boundary protection in MonospaceParser.matchFieldMapping used by live tester.
        assertNull(MonospaceParser.matchFieldMapping("Username", mappings))
        assertNotNull(MonospaceParser.matchFieldMapping("First name", mappings))
    }

    @Test
    fun autoPaste_realWorldBotReplyFormatsAndMetadataSources() {
        // Plain non-monospace text must be ignored completely.
        val plainOnly = MonospaceParser.parse("First name: Anjali\nPassword: 1234", emptyList())
        assertTrue(plainOnly.isEmpty())

        // Multiple monospace fields on one line + emoji prefix + sentence without colon.
        val messy = "✅ First name: `Anjali`   Login: `user_77`\nYour password is `998877`\nSecret Token: `tok_abc`"
        val parsed = MonospaceParser.parseBacktickPreview(messy)
        assertEquals(4, parsed.size)
        assertEquals("First name", parsed[0].label)
        assertEquals("Anjali", parsed[0].value)
        assertEquals("Login", parsed[1].label)
        assertEquals("user_77", parsed[1].value)
        assertEquals("Your password is", parsed[2].label)
        assertEquals("998877", parsed[2].value)
        assertEquals("Secret Token", parsed[3].label)
        assertEquals("tok_abc", parsed[3].value)

        val mappings = AppSettings.defaultFieldMappings()

        // Matches via contentDescription, viewIdName, headingAbove, and direct fallback.
        assertEquals(
            "Anjali",
            FieldMatcher.findMatch(FieldMatcher.FieldMetadata(contentDescription = "Full name"), parsed, mappings)?.capturedField?.value
        )
        assertEquals(
            "user_77",
            FieldMatcher.findMatch(FieldMatcher.FieldMetadata(viewIdName = "login_username"), parsed, mappings)?.capturedField?.value
        )
        assertEquals(
            "998877",
            FieldMatcher.findMatch(FieldMatcher.FieldMetadata(headingAbove = "Password"), parsed, mappings)?.capturedField?.value
        )
        assertEquals(
            "tok_abc",
            FieldMatcher.findMatch(FieldMatcher.FieldMetadata(hint = "Enter Secret Token"), parsed, mappings)?.capturedField?.value
        )

        // Unrelated field gets NO guess instead of wrong data.
        assertNull(
            FieldMatcher.findMatch(FieldMatcher.FieldMetadata(hint = "Phone number"), parsed, mappings)
        )
    }

    @Test
    fun sessionRecordBuffer_caseInsensitiveUpdatesAndExtraMessages() {
        val buffer = SessionRecordBuffer()
        buffer.mergeFields(listOf(CapturedField("First name", "Anjali")))
        buffer.mergeFields(listOf(CapturedField("first name", "Anjali Rajput")))
        buffer.mergeFields(listOf(CapturedField("Password", "123456")))

        val snap = buffer.snapshot()
        assertEquals(2, snap.fields.size)
        assertEquals("Anjali Rajput", snap.fields.first { it.label.equals("First name", ignoreCase = true) }.value)
        assertEquals("", snap.rollNumber)
        assertFalse(snap.fields.first { it.label == "Password" }.isRollNumber)
    }
}

