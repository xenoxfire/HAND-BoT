package com.example.domain.totp

import java.nio.ByteBuffer
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlin.math.pow

data class TotpResult(
    val code: String,
    val remainingSeconds: Int,
    val periodSeconds: Int = 30
)

/**
 * Pure RFC 6238 TOTP generator (HMAC-SHA1, 6 digits, 30-second step).
 */
object TotpGenerator {

    private const val BASE32_ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"
    private const val DEFAULT_PERIOD_SECONDS = 30
    private const val DEFAULT_DIGITS = 6

    fun generate(
        base32Secret: String,
        timestampMillis: Long = System.currentTimeMillis(),
        periodSeconds: Int = DEFAULT_PERIOD_SECONDS,
        digits: Int = DEFAULT_DIGITS
    ): TotpResult {
        val secretBytes = decodeBase32(base32Secret)
        require(secretBytes.isNotEmpty()) { "Clipboard does not contain a valid Base32 2FA key." }

        val epochSeconds = timestampMillis / 1000L
        val counter = epochSeconds / periodSeconds
        val remaining = periodSeconds - (epochSeconds % periodSeconds).toInt()

        val counterBytes = ByteBuffer.allocate(8).putLong(counter).array()
        val mac = Mac.getInstance("HmacSHA1")
        mac.init(SecretKeySpec(secretBytes, "HmacSHA1"))
        val hash = mac.doFinal(counterBytes)

        val offset = hash[hash.size - 1].toInt() and 0x0F
        val binary =
            ((hash[offset].toInt() and 0x7F) shl 24) or
                ((hash[offset + 1].toInt() and 0xFF) shl 16) or
                ((hash[offset + 2].toInt() and 0xFF) shl 8) or
                (hash[offset + 3].toInt() and 0xFF)

        val mod = 10.0.pow(digits.toDouble()).toInt()
        val otp = (binary % mod).toString().padStart(digits, '0')
        return TotpResult(code = otp, remainingSeconds = remaining, periodSeconds = periodSeconds)
    }

    fun isValidBase32(input: String): Boolean {
        return try {
            decodeBase32(input).size >= 5
        } catch (_: IllegalArgumentException) {
            false
        }
    }

    fun decodeBase32(rawInput: String): ByteArray {
        val cleaned = rawInput
            .trim()
            .replace(" ", "")
            .replace("-", "")
            .replace("\n", "")
            .replace("\r", "")
            .uppercase()
            .trimEnd('=')

        require(cleaned.length >= 8) { "2FA secret is too short to be a valid Base32 key." }

        var buffer = 0
        var bitsLeft = 0
        val output = ArrayList<Byte>(cleaned.length * 5 / 8)

        for (char in cleaned) {
            val value = BASE32_ALPHABET.indexOf(char)
            require(value >= 0) { "Clipboard is not a valid Base32 2FA key." }
            buffer = (buffer shl 5) or value
            bitsLeft += 5
            if (bitsLeft >= 8) {
                output.add(((buffer shr (bitsLeft - 8)) and 0xFF).toByte())
                bitsLeft -= 8
            }
        }
        require(output.isNotEmpty()) { "Clipboard is not a valid Base32 2FA key." }
        return output.toByteArray()
    }
}
