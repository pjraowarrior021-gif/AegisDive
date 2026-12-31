package dev.aegisdive.engine

import dev.aegisdive.safety.ApprovalGate
import dev.aegisdive.safety.SafetyFirewall
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EngineCycle4StressTest {

    private fun node(i: Int, text: String) = UiNode(
        index = i, nodeKey = "k$i", className = "android.widget.Button", text = text,
        bounds = NodeBounds(100, 100 + i * 100, 500, 180 + i * 100), clickable = true,
    )

    private class Bridge(var cur: UiSnapshot, var next: UiSnapshot = cur) : PhoneEngine.DeviceBridge {
        var calls = 0
        override suspend fun snapshot(): UiSnapshot = cur
        override suspend fun tapNode(node: UiNode, screenW: Int, screenH: Int): Boolean { calls++; cur = next; return true }
        override suspend fun typeText(node: UiNode, text: String): Boolean { calls++; cur = next; return true }
        override suspend fun scroll(direction: ScrollDirection, screenW: Int, screenH: Int): Boolean { calls++; cur = next; return true }
        override suspend fun globalNav(nav: NavAction): Boolean { calls++; cur = next; return true }
        override suspend fun openIntent(intent: ScreenAction.OpenIntent): Boolean { calls++; cur = next; return true }
        override suspend fun showGuideHighlight(node: UiNode, spokenInstruction: String) { calls++ }
        override suspend fun speak(message: String) = Unit
    }

    @Test
    fun rapidRepeatedClicksTriggerLoopGuardAndRateLimit() = runTest {
        val s1 = UiSnapshot(1, "com.safe.app", 1080, 2400, nodes = listOf(node(0, "Refresh")))
        val bridge = Bridge(s1, s1)
        val engine = PhoneEngine(bridge, firewall = SafetyFirewall(maxActionsPerMinute = 3, maxStepsPerRun = 10))
        engine.startNewGoal()

        val outcomes = (1..5).map { engine.executeStep("refresh", AgentMode.DO, ScreenAction.TapNode(0)) }
        assertTrue(outcomes.any { it is StepOutcome.RefusedStaleOrLoop })
        assertTrue(bridge.calls <= 3)
    }

    @Test
    fun approvalExpiryInvalidTokenAndBatchStopOnFailure() = runTest {
        var now = 0L
        val gate = ApprovalGate(clockMs = { now }, timeoutMs = 1_000L)
        val s1 = UiSnapshot(1, "com.chat.app", 1080, 2400, nodes = listOf(node(0, "Send")))
        val s2 = UiSnapshot(2, "com.chat.app", 1080, 2400, nodes = listOf(node(0, "Sent")))
        val engine = PhoneEngine(Bridge(s1, s2), approvalGate = gate)
        engine.startNewGoal()

        // Invalid token rejected
        val invalid = engine.executeStep("g", AgentMode.DO, ScreenAction.TapNode(0, riskClaim = SafetyFirewall.RiskClaim.SEND), approvedTokenId = "fake")
        assertTrue(invalid is StepOutcome.Blocked)

        // Expired token rejected
        val req = engine.executeStep("g", AgentMode.DO, ScreenAction.TapNode(0, riskClaim = SafetyFirewall.RiskClaim.SEND))
        val tok = (req as StepOutcome.AwaitingConfirm).tokenId
        now += 5_000L
        val expired = engine.executeStep("g", AgentMode.DO, ScreenAction.TapNode(0, riskClaim = SafetyFirewall.RiskClaim.SEND), approvedTokenId = tok)
        assertTrue(expired is StepOutcome.Blocked)
        assertEquals("APPROVAL_EXPIRED", (expired as StepOutcome.Blocked).reasonCode)

        // GUIDE_ONLY with null target hands to user
        val guideNullGate = object : PhoneEngine.SecondarySafetyGate {
            override suspend fun evaluate(userGoal: String, snapshot: UiSnapshot, proposedAction: ScreenAction, targetNode: UiNode?, isTainted: Boolean) =
                PhoneEngine.SecondaryVerdict(PhoneEngine.SecondaryAction.GUIDE_ONLY, "G", "guide")
        }
        val nullTargetOutcome = PhoneEngine(Bridge(s1), secondaryGate = guideNullGate).executeStep("g", AgentMode.DO, ScreenAction.Scroll(ScrollDirection.DOWN))
        assertTrue(nullTargetOutcome is StepOutcome.HandedToUser)

        // Batch stops on first non-Verified result: Send stops at AwaitingConfirm, safe Refresh stops at Unconfirmed
        val bBatchSend = Bridge(s1, s1)
        val batchSendRes = PhoneEngine(bBatchSend).executeBatch("g", AgentMode.DO, listOf(ScreenAction.TapNode(0), ScreenAction.TapNode(0)))
        assertEquals(1, batchSendRes.size)
        assertTrue(batchSendRes.first() is StepOutcome.AwaitingConfirm)

        val safeSnap = UiSnapshot(1, "com.safe.app", 1080, 2400, nodes = listOf(node(0, "Refresh")))
        val bBatch = Bridge(safeSnap, safeSnap)
        val batchRes = PhoneEngine(bBatch).executeBatch("g", AgentMode.DO, listOf(ScreenAction.TapNode(0), ScreenAction.TapNode(0)))
        assertEquals(1, batchRes.size)
        assertTrue(batchRes.first() is StepOutcome.Unconfirmed)
    }

    @Test
    fun phoneCarryEnforcesMaxSlotsBlankRejectionAndClear() {
        val carry = PhoneCarry()
        assertFalse(carry.store("  ", "value"))
        assertFalse(carry.store("otp", "OTP is 123456"))
        repeat(10) { i -> assertTrue(carry.store("slot$i", "val$i")) }
        assertNull(carry.retrieve("slot0")) // evicted after MAX_SLOTS=8
        assertEquals("val9", carry.retrieve("slot9"))
        carry.clear()
        assertNull(carry.retrieve("slot9"))
    }
}
