package dev.aegisdive.engine

import dev.aegisdive.safety.ApprovalGate
import dev.aegisdive.safety.RedactedAuditLogger
import dev.aegisdive.safety.SafetyFirewall
import dev.aegisdive.safety.TaintTracker

/**
 * Decoupled, unit-testable core execution engine:
 *   find -> Layer 1 SafetyFirewall -> Layer 2 SecondarySafetyGate (Decision 2)
 *        -> ApprovalGate (if needed) -> FreshnessGuard (anti-TOCTOU)
 *        -> act -> prove (re-read live screen) -> next or STOP
 *
 * Contains zero Android framework dependencies so every security invariant is tested in JVM.
 */
class PhoneEngine(
    private val bridge: DeviceBridge,
    private val firewall: SafetyFirewall = SafetyFirewall(),
    private val approvalGate: ApprovalGate = ApprovalGate(),
    private val taintTracker: TaintTracker = TaintTracker(),
    private val loopGuard: LoopGuard = LoopGuard(),
    private val auditLogger: RedactedAuditLogger = RedactedAuditLogger(),
    private val secondaryGate: SecondarySafetyGate? = null,
) {
    interface DeviceBridge {
        suspend fun snapshot(): UiSnapshot
        suspend fun tapNode(node: UiNode, screenW: Int, screenH: Int): Boolean
        suspend fun typeText(node: UiNode, text: String): Boolean
        suspend fun scroll(direction: ScrollDirection, screenW: Int, screenH: Int): Boolean
        suspend fun globalNav(nav: NavAction): Boolean
        suspend fun openIntent(intent: ScreenAction.OpenIntent): Boolean
        suspend fun showGuideHighlight(node: UiNode, spokenInstruction: String)
        suspend fun speak(message: String)
    }

    /** Optional Layer-2 probabilistic gate (e.g. Google Gemini Decision 2). */
    interface SecondarySafetyGate {
        suspend fun evaluate(
            userGoal: String,
            snapshot: UiSnapshot,
            proposedAction: ScreenAction,
            targetNode: UiNode?,
            isTainted: Boolean,
        ): SecondaryVerdict
    }

    data class SecondaryVerdict(
        val action: SecondaryAction,
        val reasonCode: String,
        val message: String,
        val promptInjectionDetected: Boolean = false,
        val needsScreenshotVision: Boolean = false,
        val riskScore: Float = 0f,
        val confidence: Float = 1f,
    )

    enum class SecondaryAction {
        ALLOW,
        GUIDE_ONLY,
        REQUIRE_CONFIRM,
        HAND_TO_USER,
        HARD_BLOCK,
    }

    private var stepIndex = 0
    @Volatile
    private var cancelled = false

    fun startNewGoal() {
        cancelled = false
        stepIndex = 0
        taintTracker.resetForNewUserGoal()
        loopGuard.reset()
        approvalGate.clearAll()
        firewall.resetRateLimit()
    }

    fun cancelRun() {
        cancelled = true
        approvalGate.clearAll()
    }

    /**
     * Executes a single step through all safety gates.
     * In a batch, callers MUST stop immediately on any non-[StepOutcome.Verified] result.
     */
    suspend fun executeStep(
        userGoal: String,
        mode: AgentMode,
        action: ScreenAction,
        approvedTokenId: String? = null,
    ): StepOutcome {
        if (cancelled) {
            return StepOutcome.Blocked("RUN_CANCELLED", "Run stopped by user.")
        }

        val before = bridge.snapshot()
        // Any screen read marks the session tainted for authorization checks
        taintTracker.markTainted(TaintTracker.TaintSource.ACCESSIBILITY_TREE)

        if (action is ScreenAction.SpeakOnly) {
            bridge.speak(action.message)
            return StepOutcome.Verified(action.message, before)
        }

        if (mode == AgentMode.ASK) {
            return StepOutcome.HandedToUser("ASK_MODE_READ_ONLY", "Ask mode is read-only; no actions executed.")
        }

        val targetNode = when (action) {
            is ScreenAction.TapNode -> before.nodes.firstOrNull { it.index == action.targetNodeIndex }
            is ScreenAction.TypeText -> before.nodes.firstOrNull { it.index == action.targetNodeIndex }
            is ScreenAction.GuideHighlight -> before.nodes.firstOrNull { it.index == action.targetNodeIndex }
            else -> null
        }

        if ((action is ScreenAction.TapNode || action is ScreenAction.TypeText || action is ScreenAction.GuideHighlight) &&
            targetNode == null
        ) {
            return StepOutcome.RefusedStaleOrLoop("TARGET_NOT_FOUND", "Target control missing from current screen.")
        }

        // Layer 1: Deterministic Safety Firewall (can NEVER be overridden)
        val fwActionType = when (action) {
            is ScreenAction.TapNode -> SafetyFirewall.ActionType.TAP
            is ScreenAction.TypeText -> SafetyFirewall.ActionType.TYPE_TEXT
            is ScreenAction.Scroll -> SafetyFirewall.ActionType.SCROLL
            is ScreenAction.GlobalNav -> SafetyFirewall.ActionType.GLOBAL_NAV
            is ScreenAction.OpenIntent -> SafetyFirewall.ActionType.OPEN_INTENT
            is ScreenAction.GuideHighlight -> SafetyFirewall.ActionType.READ_ONLY
            is ScreenAction.SpeakOnly -> SafetyFirewall.ActionType.READ_ONLY
        }
        val fwCtx = SafetyFirewall.ScreenContext(
            packageName = (action as? ScreenAction.OpenIntent)?.packageName ?: before.packageName,
            isFlagSecure = before.isFlagSecure,
            hasUnreadableWindow = before.hasUnreadableWindow,
            visibleTexts = before.nodes.mapNotNull { it.effectiveLabel.takeIf(String::isNotBlank) },
            targetLabel = when (action) {
                is ScreenAction.TypeText -> "${targetNode?.effectiveLabel.orEmpty()} ${action.textToType}"
                else -> targetNode?.effectiveLabel.orEmpty()
            },
            targetIsPasswordField = targetNode?.password == true,
            targetInputType = targetNode?.inputTypeHint.orEmpty(),
            targetContentDesc = targetNode?.contentDescription.orEmpty(),
            actionType = fwActionType,
            modelRiskClaim = when (action) {
                is ScreenAction.TapNode -> action.riskClaim
                is ScreenAction.TypeText -> action.riskClaim
                else -> SafetyFirewall.RiskClaim.NONE
            },
            modelClaimsUserAuthorized = when (action) {
                is ScreenAction.TapNode -> action.modelClaimsUserAuthorized
                is ScreenAction.TypeText -> action.modelClaimsUserAuthorized
                else -> false
            },
            isTainted = taintTracker.isTainted,
            stepIndex = stepIndex,
        )

        // Also never launch intents while foregrounded inside a blocked banking/UPI/security app
        if (action is ScreenAction.OpenIntent) {
            val fgBlock = firewall.blocklist.isBlocked(before.packageName)
            if (fgBlock != null) {
                val msg = "Hard-blocked: cannot operate or launch intents from a blocked app."
                auditLogger.log("ACTION", before.packageName, mode.name, "HARD_BLOCK", "BLOCKED_FOREGROUND_${fgBlock.category.name}", msg, taintTracker.isTainted)
                bridge.speak(msg)
                return StepOutcome.Blocked("BLOCKED_FOREGROUND_${fgBlock.category.name}", msg)
            }
        }

        val l1 = firewall.evaluate(fwCtx)
        if (l1.verdict == SafetyFirewall.Verdict.HARD_BLOCK) {
            auditLogger.log("ACTION", before.packageName, mode.name, "HARD_BLOCK", l1.reasonCode, l1.humanMessage, taintTracker.isTainted)
            bridge.speak(l1.humanMessage)
            return StepOutcome.Blocked(l1.reasonCode, l1.humanMessage)
        }
        if (l1.verdict == SafetyFirewall.Verdict.HAND_TO_USER) {
            auditLogger.log("ACTION", before.packageName, mode.name, "HAND_TO_USER", l1.reasonCode, l1.humanMessage, taintTracker.isTainted)
            bridge.speak(l1.humanMessage)
            return StepOutcome.HandedToUser(l1.reasonCode, l1.humanMessage)
        }

        // Guide mode (or explicit GuideHighlight): draw highlight & speak, NEVER tap!
        if (action is ScreenAction.GuideHighlight || (mode == AgentMode.GUIDE && targetNode != null)) {
            val node = targetNode!!
            val instruction = when (action) {
                is ScreenAction.GuideHighlight -> action.spokenInstruction
                is ScreenAction.TapNode -> "Tap '${node.effectiveLabel}'"
                is ScreenAction.TypeText -> "Type in '${node.effectiveLabel}'"
                else -> "Look here"
            }
            bridge.showGuideHighlight(node, instruction)
            bridge.speak(instruction)
            auditLogger.log("GUIDE", before.packageName, mode.name, "GUIDED", "GUIDE_HIGHLIGHT", instruction, taintTracker.isTainted)
            return StepOutcome.Guided(node, instruction)
        }

        // Layer 2: Calibrated Decision 2 Gate (fail-closed, never downgrades Layer 1)
        var effectiveRequireConfirm = (l1.verdict == SafetyFirewall.Verdict.REQUIRE_CONFIRM)
        var confirmReason = l1.humanMessage
        var confirmRisk = l1.reasonCode

        if (secondaryGate != null && fwActionType != SafetyFirewall.ActionType.READ_ONLY) {
            val l2 = secondaryGate.evaluate(userGoal, before, action, targetNode, taintTracker.isTainted)
            when (l2.action) {
                SecondaryAction.HARD_BLOCK -> {
                    auditLogger.log("ACTION", before.packageName, mode.name, "HARD_BLOCK", l2.reasonCode, l2.message, taintTracker.isTainted)
                    bridge.speak(l2.message)
                    return StepOutcome.Blocked(l2.reasonCode, l2.message)
                }
                SecondaryAction.HAND_TO_USER -> {
                    auditLogger.log("ACTION", before.packageName, mode.name, "HAND_TO_USER", l2.reasonCode, l2.message, taintTracker.isTainted)
                    bridge.speak(l2.message)
                    return StepOutcome.HandedToUser(l2.reasonCode, l2.message)
                }
                SecondaryAction.GUIDE_ONLY -> {
                    if (targetNode != null) {
                        bridge.showGuideHighlight(targetNode, l2.message)
                        bridge.speak(l2.message)
                        return StepOutcome.Guided(targetNode, l2.message)
                    }
                    return StepOutcome.HandedToUser(l2.reasonCode, l2.message)
                }
                SecondaryAction.REQUIRE_CONFIRM -> {
                    effectiveRequireConfirm = true
                    confirmReason = l2.message
                    confirmRisk = l2.reasonCode
                }
                SecondaryAction.ALLOW -> Unit
            }
        }

        // Single-use Target-Bound Approval Gate (binds action payload so tokens cannot be swapped)
        val boundTarget = when (action) {
            is ScreenAction.TypeText -> "${targetNode?.effectiveLabel.orEmpty()}::TEXT::${action.textToType}"
            is ScreenAction.OpenIntent -> "INTENT::${action.action}::${action.packageName.orEmpty()}"
            is ScreenAction.Scroll -> "SCROLL::${action.direction.name}"
            is ScreenAction.GlobalNav -> "NAV::${action.nav.name}"
            else -> targetNode?.effectiveLabel.orEmpty()
        }
        val fingerprint = ApprovalGate.ActionFingerprint(
            packageName = before.packageName,
            actionType = fwActionType.name,
            targetLabel = boundTarget,
            targetBounds = targetNode?.bounds?.asKey().orEmpty(),
            screenHash = before.screenHash,
        )

        if (effectiveRequireConfirm) {
            if (approvedTokenId == null) {
                val issued = approvalGate.issue(fingerprint, confirmReason, confirmRisk)
                auditLogger.log("CONFIRM", before.packageName, mode.name, "PENDING", confirmRisk, confirmReason, taintTracker.isTainted)
                bridge.speak(confirmReason)
                return StepOutcome.AwaitingConfirm(issued.tokenId, targetNode?.bounds, confirmReason, confirmRisk)
            }
            when (val res = approvalGate.consumeIfValid(approvedTokenId, fingerprint)) {
                ApprovalGate.ConsumptionResult.APPROVED -> Unit
                ApprovalGate.ConsumptionResult.DENIED_EXPIRED ->
                    return StepOutcome.Blocked("APPROVAL_EXPIRED", "Confirmation timed out. Action cancelled.")
                ApprovalGate.ConsumptionResult.DENIED_TARGET_CHANGED ->
                    return StepOutcome.RefusedStaleOrLoop("APPROVAL_TARGET_CHANGED", "Screen changed while waiting for approval. Action cancelled.")
                ApprovalGate.ConsumptionResult.DENIED_NOT_FOUND_OR_USED ->
                    return StepOutcome.Blocked("APPROVAL_INVALID", "Confirmation token was invalid or already used.")
            }
        }

        // Loop Guard
        val sig = "${fwActionType.name}:${targetNode?.nodeKey ?: action.hashCode()}"
        loopGuard.checkBeforeAction(before.screenHash, sig)?.let { loopErr ->
            auditLogger.log("LOOP", before.packageName, mode.name, "REFUSED", "LOOP_DETECTED", loopErr, taintTracker.isTainted)
            return StepOutcome.RefusedStaleOrLoop("LOOP_DETECTED", loopErr)
        }

        // Anti-TOCTOU Freshness Check right before dispatch
        val liveCheck = bridge.snapshot()
        val liveTarget = if (targetNode != null) {
            when (val fresh = FreshnessGuard.verifyTargetStillValid(before.packageName, targetNode, liveCheck)) {
                is FreshnessGuard.CheckResult.Fresh -> fresh.liveNode
                is FreshnessGuard.CheckResult.Stale -> {
                    auditLogger.log("TOCTOU", before.packageName, mode.name, "REFUSED", "STALE_TARGET", fresh.reason, taintTracker.isTainted)
                    return StepOutcome.RefusedStaleOrLoop("STALE_TARGET", fresh.reason)
                }
            }
        } else null

        if (cancelled) return StepOutcome.Blocked("RUN_CANCELLED", "Run stopped by user.")

        // Act
        val dispatched = when (action) {
            is ScreenAction.TapNode -> bridge.tapNode(liveTarget!!, liveCheck.screenWidth, liveCheck.screenHeight)
            is ScreenAction.TypeText -> bridge.typeText(liveTarget!!, action.textToType)
            is ScreenAction.Scroll -> bridge.scroll(action.direction, liveCheck.screenWidth, liveCheck.screenHeight)
            is ScreenAction.GlobalNav -> bridge.globalNav(action.nav)
            is ScreenAction.OpenIntent -> bridge.openIntent(action)
            is ScreenAction.GuideHighlight -> true
            is ScreenAction.SpeakOnly -> true
        }

        if (!dispatched) {
            auditLogger.log("ACTION", before.packageName, mode.name, "FAILED", "DISPATCH_FAILED", "Android rejected action.", taintTracker.isTainted)
            return StepOutcome.RefusedStaleOrLoop("DISPATCH_FAILED", "Action could not be performed on screen.")
        }

        firewall.recordExecutedAction()
        stepIndex++

        // Prove: re-read screen after action
        val after = bridge.snapshot()
        loopGuard.recordOutcome(before.screenHash, after.screenHash, sig)
        if (loopGuard.isStuckNoChange()) {
            return StepOutcome.RefusedStaleOrLoop("NO_CHANGE_LOOP", "Screen did not change after repeated actions.")
        }

        val changed = before.screenHash != after.screenHash
        val msg = if (changed) "Done and verified." else "Action sent; screen looks unchanged."
        auditLogger.log("ACTION", after.packageName, mode.name, if (changed) "VERIFIED" else "UNCONFIRMED", "EXECUTED", msg, taintTracker.isTainted)

        return if (changed) {
            StepOutcome.Verified(msg, after)
        } else {
            StepOutcome.Unconfirmed(msg, after)
        }
    }

    /** Executes a sequence of steps and halts immediately on the FIRST non-Verified outcome. */
    suspend fun executeBatch(
        userGoal: String,
        mode: AgentMode,
        actions: List<ScreenAction>,
    ): List<StepOutcome> {
        val results = mutableListOf<StepOutcome>()
        for (action in actions) {
            val outcome = executeStep(userGoal, mode, action)
            results += outcome
            if (outcome !is StepOutcome.Verified) break
        }
        return results
    }
}
