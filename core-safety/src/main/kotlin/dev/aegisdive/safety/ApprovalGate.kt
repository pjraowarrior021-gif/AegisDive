package dev.aegisdive.safety

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap

/**
 * Single-use, time-bounded, target-bound approval tokens for sensitive actions
 * (inspired by icodehq/icode-dive Confirm Pill + OpenPhoneUse post-card re-check).
 *
 * Invariants:
 * - Every token expires automatically after [DEFAULT_TIMEOUT_MS] (30 s); timeout = DENY.
 * - Every token is single-use: redeeming it removes it immediately.
 * - Token is cryptographically bound to (packageName, actionType, targetHash, screenHash):
 *   if the screen or button changed while the user was deciding, consumption FAILS.
 */
class ApprovalGate(
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val timeoutMs: Long = DEFAULT_TIMEOUT_MS,
    private val random: SecureRandom = SecureRandom(),
) {
    data class ActionFingerprint(
        val packageName: String,
        val actionType: String,
        val targetLabel: String,
        val targetBounds: String,
        val screenHash: String,
    ) {
        fun digest(): String {
            val md = MessageDigest.getInstance("SHA-256")
            val payload = listOf(packageName, actionType, targetLabel, targetBounds, screenHash)
                .joinToString(separator = "") { "${it.length}:$it;" }
            return md.digest(payload.toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it) }
        }
    }

    data class PendingApproval(
        val tokenId: String,
        val fingerprintDigest: String,
        val reason: String,
        val riskLabel: String,
        val createdAtMs: Long,
        val expiresAtMs: Long,
    ) {
        fun remainingMs(nowMs: Long): Long = (expiresAtMs - nowMs).coerceAtLeast(0L)
    }

    private val pending = ConcurrentHashMap<String, PendingApproval>()

    fun issue(fingerprint: ActionFingerprint, reason: String, riskLabel: String): PendingApproval {
        pruneExpired()
        if (pending.size >= MAX_PENDING_APPROVALS) {
            val oldest = pending.entries.minByOrNull { it.value.createdAtMs }?.key
            if (oldest != null) pending.remove(oldest)
        }
        val now = clockMs()
        val token = ByteArray(16).also { random.nextBytes(it) }.joinToString("") { "%02x".format(it) }
        val approval = PendingApproval(
            tokenId = token,
            fingerprintDigest = fingerprint.digest(),
            reason = reason,
            riskLabel = riskLabel,
            createdAtMs = now,
            expiresAtMs = now + timeoutMs,
        )
        pending[token] = approval
        return approval
    }

    /**
     * Atomically consumes a token only if:
     * 1) It exists (was never used or denied).
     * 2) It has not expired.
     * 3) The live action fingerprint immediately before dispatch matches verbatim.
     */
    fun consumeIfValid(tokenId: String, liveFingerprint: ActionFingerprint): ConsumptionResult {
        val approval = pending.remove(tokenId) ?: return ConsumptionResult.DENIED_NOT_FOUND_OR_USED
        if (clockMs() > approval.expiresAtMs) {
            return ConsumptionResult.DENIED_EXPIRED
        }
        val expected = approval.fingerprintDigest
        val actual = liveFingerprint.digest()
        if (!MessageDigest.isEqual(expected.toByteArray(Charsets.UTF_8), actual.toByteArray(Charsets.UTF_8))) {
            return ConsumptionResult.DENIED_TARGET_CHANGED
        }
        return ConsumptionResult.APPROVED
    }

    fun deny(tokenId: String) {
        pending.remove(tokenId)
    }

    fun clearAll() {
        pending.clear()
    }

    fun pruneExpired() {
        val now = clockMs()
        pending.entries.removeIf { now > it.value.expiresAtMs }
    }

    enum class ConsumptionResult {
        APPROVED,
        DENIED_NOT_FOUND_OR_USED,
        DENIED_EXPIRED,
        DENIED_TARGET_CHANGED,
    }

    companion object {
        const val DEFAULT_TIMEOUT_MS = 30_000L
        const val MAX_PENDING_APPROVALS = 64
    }
}
