package dev.aegisdive.safety

/**
 * Deterministic on-device PII and secret redactor.
 *
 * Runs BEFORE:
 * 1) Any UI tree or text leaves the device for Gemini / cloud models (critical for Free Tier privacy).
 * 2) Any event is written to the local JSONL diagnostic audit logger.
 */
object PiiRedactor {

    data class RedactionResult(
        val text: String,
        val redactionCount: Int,
        val categories: Set<String>,
    )

    private val API_KEY_REGEX = Regex(
        """(?i)(AIza[0-9A-Za-z\-_]{20,}|sk-[A-Za-z0-9\-_]{20,}|gsk_[A-Za-z0-9]{20,}|gh[pousr]_[A-Za-z0-9]{20,}|Bearer\s+[A-Za-z0-9._\-]{16,})"""
    )

    // UPI VPA handles common in India (avoids blindly stripping generic '@', matches known PSP suffixes or .upi)
    private val UPI_VPA_REGEX = Regex(
        """(?i)\b[a-z0-9.\-_]{2,64}@(ybl|ibl|axl|okaxis|okhdfcbank|okicici|oksbi|paytm|upi|apl|sbi|icici|hdfcbank|axisbank|kotak|fbl|idfcbank|barodampay|waaxis|wahdfcbank|waicici|wasbi|jupiteraxis|naviaxis|pingpay|ptaxis|pthdfc|ptsbi|ptyes)\b"""
    )

    // Indian PAN: 5 letters + 4 digits + 1 letter
    private val PAN_REGEX = Regex("""\b[A-Z]{5}[0-9]{4}[A-Z]\b""")

    // Aadhaar: 12 digits in 4-4-4 or contiguous groups (starting 2-9)
    private val AADHAAR_REGEX = Regex("""\b[2-9][0-9]{3}[\s\-]?[0-9]{4}[\s\-]?[0-9]{4}\b""")

    // Payment card candidates: 13-19 digits with optional spaces or dashes (verified with Luhn check!)
    private val CARD_CANDIDATE_REGEX = Regex("""\b\d(?:[\s\-]?\d){12,18}\b""")

    // OTP / verification codes near OTP context words (English + Hinglish/Hindi)
    private val OTP_CONTEXT_REGEX = Regex(
        """(?i)((?:otp|one[\s\-]?time\s+password|verification\s+code|security\s+code|login\s+code|cvv|cvc|mpin|upi\s+pin|pin|passcode|ओटीपी|पिन)(?:[\s:\-=]{0,4}(?:is|hai))?[\s:\-=]{0,4})(\d{3,8})\b"""
    )

    // Standalone email addresses
    private val EMAIL_REGEX = Regex("""(?i)\b[a-z0-9._%+\-]+@[a-z0-9.\-]+\.[a-z]{2,}\b""")

    // Indian mobile numbers (+91 or 10 digits starting 6-9)
    private val IN_PHONE_REGEX = Regex("""(?<!\w)(?:\+91[\s\-]?|0)?[6-9]\d{4}[\s\-]?\d{5}\b""")

    // IFSC bank code: 4 uppercase letters + 0 + 6 alphanumeric
    private val IFSC_REGEX = Regex("""\b[A-Z]{4}0[A-Z0-9]{6}\b""")

    const val MAX_INPUT_LEN = 200_000

    fun redact(input: String): RedactionResult {
        if (input.isEmpty()) return RedactionResult("", 0, emptySet())
        var result = if (input.length > MAX_INPUT_LEN) input.take(MAX_INPUT_LEN) else input
        var count = 0
        val categories = mutableSetOf<String>()

        // Order matters: secrets & structured IDs before generic digit patterns
        result = API_KEY_REGEX.replace(result) {
            count++; categories += "API_KEY"; "[REDACTED_SECRET]"
        }
        result = OTP_CONTEXT_REGEX.replace(result) { m ->
            count++; categories += "OTP_PIN"; "${m.groupValues[1]}[REDACTED_CODE]"
        }
        result = CARD_CANDIDATE_REGEX.replace(result) { m ->
            val digits = m.value.filter { it.isDigit() }
            if (digits.length in 13..19 && passesLuhn(digits)) {
                count++; categories += "CARD"
                "[REDACTED_CARD]"
            } else {
                m.value
            }
        }
        result = UPI_VPA_REGEX.replace(result) {
            count++; categories += "UPI_VPA"; "[REDACTED_UPI_ID]"
        }
        result = PAN_REGEX.replace(result) {
            count++; categories += "PAN"; "[REDACTED_PAN]"
        }
        result = IFSC_REGEX.replace(result) {
            count++; categories += "IFSC"; "[REDACTED_IFSC]"
        }
        result = AADHAAR_REGEX.replace(result) { m ->
            // Guard against mistaking plain timestamps/order IDs unless spaced or 12 digits
            val digits = m.value.filter { it.isDigit() }
            if (digits.length == 12) {
                count++; categories += "AADHAAR"; "[REDACTED_AADHAAR]"
            } else {
                m.value
            }
        }
        result = EMAIL_REGEX.replace(result) {
            count++; categories += "EMAIL"; "[REDACTED_EMAIL]"
        }
        result = IN_PHONE_REGEX.replace(result) {
            count++; categories += "PHONE"; "[REDACTED_PHONE]"
        }

        return RedactionResult(result, count, categories)
    }

    /** Returns true if text contains probable OTP/PIN/secret/card indicators. */
    fun containsHighRiskSecret(input: String): Boolean {
        if (input.isEmpty()) return false
        val bounded = if (input.length > MAX_INPUT_LEN) input.take(MAX_INPUT_LEN) else input
        if (API_KEY_REGEX.containsMatchIn(bounded)) return true
        if (OTP_CONTEXT_REGEX.containsMatchIn(bounded)) return true
        if (CARD_CANDIDATE_REGEX.findAll(bounded).any { passesLuhn(it.value.filter(Char::isDigit)) }) return true
        if (PAN_REGEX.containsMatchIn(bounded)) return true
        return false
    }

    internal fun passesLuhn(digits: String): Boolean {
        if (digits.length < 13 || digits.any { !it.isDigit() }) return false
        var sum = 0
        var doubleNext = false
        for (i in digits.length - 1 downTo 0) {
            var d = digits[i] - '0'
            if (doubleNext) {
                d *= 2
                if (d > 9) d -= 9
            }
            sum += d
            doubleNext = !doubleNext
        }
        return sum % 10 == 0
    }
}
