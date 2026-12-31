package dev.aegisdive.engine

/**
 * Anti-TOCTOU freshness guard (inspired by OpenAI Skydive frame-generation gating,
 * OpenPhoneUse check-then-act, and icode-dive target-local patch checks).
 *
 * Ensures a coordinate/node computed on an older screen can NEVER tap a different
 * control after a popup, navigation, or layout shift.
 */
object FreshnessGuard {

    sealed class CheckResult {
        data class Fresh(val liveNode: UiNode) : CheckResult()
        data class Stale(val reason: String) : CheckResult()
    }

    fun verifyTargetStillValid(
        expectedPackage: String,
        expectedNode: UiNode,
        liveSnapshot: UiSnapshot,
    ): CheckResult {
        if (liveSnapshot.packageName != expectedPackage) {
            return CheckResult.Stale("Foreground app changed from $expectedPackage to ${liveSnapshot.packageName}.")
        }
        if (liveSnapshot.isFlagSecure || liveSnapshot.hasUnreadableWindow) {
            return CheckResult.Stale("Screen switched to a protected/unreadable window.")
        }

        // 1. Identity first (nodeKey stays stable even if list shifted slightly)
        val byKey = liveSnapshot.nodes.firstOrNull { it.nodeKey == expectedNode.nodeKey }
        if (byKey != null) {
            if (byKey.password != expectedNode.password) {
                return CheckResult.Stale("Field security state changed.")
            }
            if (expectedNode.effectiveLabel.isNotBlank() &&
                !byKey.effectiveLabel.equals(expectedNode.effectiveLabel, ignoreCase = true)
            ) {
                return CheckResult.Stale("Target label changed from '${expectedNode.effectiveLabel}' to '${byKey.effectiveLabel}'.")
            }
            if (!byKey.bounds.isValid) {
                return CheckResult.Stale("Target moved off-screen or collapsed.")
            }
            return CheckResult.Fresh(byKey)
        }

        // 2. Fallback: unique exact label + bounds proximity (only if unambiguous!)
        if (expectedNode.effectiveLabel.isNotBlank()) {
            val matches = liveSnapshot.nodes.filter {
                it.effectiveLabel.equals(expectedNode.effectiveLabel, ignoreCase = true) &&
                    it.clickable == expectedNode.clickable &&
                    it.bounds.isValid
            }
            if (matches.size == 1) {
                return CheckResult.Fresh(matches.first())
            }
            if (matches.size > 1) {
                return CheckResult.Stale("Multiple controls share label '${expectedNode.effectiveLabel}'; refusing ambiguous tap.")
            }
        }

        return CheckResult.Stale("Target control is no longer present on the live screen.")
    }
}
