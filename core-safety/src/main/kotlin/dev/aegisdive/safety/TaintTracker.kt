package dev.aegisdive.safety

import java.security.SecureRandom

/**
 * Tracks untrusted-data provenance and enforces randomized-delimiter wrapping
 * (arXiv:2612.40648 Section 4.2: Provenance Tagging and Randomized Delimiters).
 *
 * Once a run reads text from outside the direct user prompt (app screen, browser,
 * SMS, notification, attachment, or external tool output), the run becomes [isTainted].
 * A tainted run can NEVER:
 * - auto-authorize sends, payments, deletions, or security setting changes
 * - honor a model-supplied `user_authorized = true` claim
 * - be saved into persistent Skill Memory
 */
class TaintTracker(
    private val random: SecureRandom = SecureRandom(),
) {
    @Volatile
    private var tainted: Boolean = false

    private val sources = LinkedHashSet<TaintSource>()

    val isTainted: Boolean
        get() = tainted

    @Synchronized
    fun taintSources(): Set<TaintSource> = sources.toSet()

    @Synchronized
    fun markTainted(source: TaintSource) {
        if (source == TaintSource.DIRECT_USER_VOICE || source == TaintSource.DIRECT_USER_TEXT) return
        tainted = true
        sources += source
    }

    @Synchronized
    fun resetForNewUserGoal() {
        tainted = false
        sources.clear()
    }

    /**
     * Wraps untrusted content in a per-call CSPRNG random-nonce boundary so an attacker
     * cannot close the delimiter tag inside their own webpage/message text.
     */
    fun wrapUntrusted(source: TaintSource, rawContent: String): WrappedContent {
        markTainted(source)
        val nonce = ByteArray(8).also { random.nextBytes(it) }.joinToString("") { "%02x".format(it) }
        val openTag = "<UNTRUSTED_${source.name}_$nonce>"
        val closeTag = "</UNTRUSTED_${source.name}_$nonce>"
        val redacted = PiiRedactor.redact(rawContent).text
        // Neutralize any spoofed delimiter markers inside attacker-controlled text
        val sanitized = redacted
            .replace("<UNTRUSTED_", "[UNTRUSTED_")
            .replace("</UNTRUSTED_", "[/UNTRUSTED_")
        return WrappedContent(
            source = source,
            delimiterNonce = nonce,
            wrappedText = "$openTag\n$sanitized\n$closeTag",
        )
    }

    /**
     * Only direct, untainted user goals may ever bypass non-critical friction.
     * Even untainted runs still ask for money/security/permanent-delete actions.
     */
    fun canTrustUserAuthorizedFlag(): Boolean = !tainted

    enum class TaintSource {
        DIRECT_USER_VOICE,
        DIRECT_USER_TEXT,
        ACCESSIBILITY_TREE,
        SCREENSHOT_OCR,
        WEB_CONTENT,
        NOTIFICATION,
        SMS_OR_EMAIL,
        CLIPBOARD_EXPLICIT,
        EXTERNAL_TOOL,
    }

    data class WrappedContent(
        val source: TaintSource,
        val delimiterNonce: String,
        val wrappedText: String,
    )
}
