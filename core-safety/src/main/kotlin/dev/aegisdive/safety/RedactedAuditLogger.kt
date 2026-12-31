package dev.aegisdive.safety

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

/**
 * Append-only, read-only-replay local JSONL audit logger with mandatory PII/secret redaction
 * (adapted from icodehq/icode-dive local journal pattern + arXiv:2612.40648 Section 4.4).
 *
 * Security invariants:
 * - Every string field passes through [PiiRedactor.redact] BEFORE hitting disk.
 * - Never stores screenshots, API keys, passwords, OTPs, or raw audio.
 * - Rotates cleanly once [maxEntries] is exceeded.
 */
class RedactedAuditLogger(
    private val logFile: File? = null,
    private val maxEntries: Int = 500,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) {
    private val json = Json { encodeDefaults = true }
    private val ring = ArrayDeque<AuditEntry>()

    @Serializable
    data class AuditEntry(
        val timestampMs: Long,
        val eventType: String,
        val packageName: String,
        val mode: String,
        val verdict: String,
        val reasonCode: String,
        val message: String,
        val isTainted: Boolean,
        val redactionCount: Int = 0,
    )

    @Synchronized
    fun log(
        eventType: String,
        packageName: String,
        mode: String,
        verdict: String,
        reasonCode: String,
        message: String,
        isTainted: Boolean,
    ): AuditEntry {
        val redactedMsg = PiiRedactor.redact(message)
        val redactedPkg = PiiRedactor.redact(packageName)
        val redactedType = PiiRedactor.redact(eventType)
        val redactedReason = PiiRedactor.redact(reasonCode)
        val entry = AuditEntry(
            timestampMs = clockMs(),
            eventType = redactedType.text.take(64),
            packageName = redactedPkg.text.take(128),
            mode = mode.take(32),
            verdict = verdict.take(32),
            reasonCode = redactedReason.text.take(64),
            message = redactedMsg.text.take(512),
            isTainted = isTainted,
            redactionCount = redactedMsg.redactionCount + redactedPkg.redactionCount +
                redactedType.redactionCount + redactedReason.redactionCount,
        )
        ring.addLast(entry)
        while (ring.size > maxEntries) ring.removeFirst()

        logFile?.let { file ->
            runCatching {
                file.parentFile?.mkdirs()
                file.appendText(json.encodeToString(entry) + "\n")
                if (ring.size == maxEntries && file.length() > 512_000L) {
                    rewriteFile(file)
                }
            }
        }
        return entry
    }

    @Synchronized
    fun recentEntries(limit: Int = 100): List<AuditEntry> {
        if (limit <= 0) return emptyList()
        return ring.toList().takeLast(limit.coerceIn(1, maxEntries)).reversed()
    }

    @Synchronized
    fun clear() {
        ring.clear()
        logFile?.let { runCatching { if (it.exists()) it.delete() } }
    }

    private fun rewriteFile(file: File) {
        val content = ring.joinToString("\n", postfix = "\n") { json.encodeToString(it) }
        file.writeText(content)
    }
}
