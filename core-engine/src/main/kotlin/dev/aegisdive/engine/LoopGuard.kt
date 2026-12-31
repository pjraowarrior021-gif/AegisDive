package dev.aegisdive.engine

/**
 * Deterministic loop guard stopping stuck agents (inspired by icodehq/icode-dive).
 * Detects:
 * - Repeating the exact same action signature on an unchanged screen hash
 * - Consecutive no-change steps beyond [maxNoChangeSteps]
 * - First failed step inside a batch halts remaining steps immediately
 */
class LoopGuard(
    private val maxRepeatedCall: Int = 2,
    private val maxNoChangeSteps: Int = 3,
) {
    private val seenActionOnScreen = mutableMapOf<String, Int>()
    private var consecutiveNoChange = 0
    private var lastScreenHash: String? = null

    fun reset() {
        seenActionOnScreen.clear()
        consecutiveNoChange = 0
        lastScreenHash = null
    }

    /** Returns an error reason if this action would loop, or null if allowed. */
    fun checkBeforeAction(screenHash: String, actionSignature: String): String? {
        val key = "$screenHash|$actionSignature"
        val count = (seenActionOnScreen[key] ?: 0) + 1
        if (count > maxRepeatedCall) {
            return "Stopped to prevent loop: repeated action on unchanged screen."
        }
        return null
    }

    fun recordOutcome(beforeHash: String, afterHash: String, actionSignature: String) {
        val key = "$beforeHash|$actionSignature"
        seenActionOnScreen[key] = (seenActionOnScreen[key] ?: 0) + 1

        if (beforeHash == afterHash) {
            consecutiveNoChange++
        } else {
            consecutiveNoChange = 0
        }
        lastScreenHash = afterHash
    }

    fun isStuckNoChange(): Boolean = consecutiveNoChange >= maxNoChangeSteps
}
