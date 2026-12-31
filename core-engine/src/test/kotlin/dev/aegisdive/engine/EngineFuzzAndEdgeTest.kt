package dev.aegisdive.engine

import dev.aegisdive.safety.SafetyFirewall
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class EngineFuzzAndEdgeTest {

    private fun n(
        i: Int,
        key: String = "k$i",
        text: String = "",
        desc: String = "",
        supp: String = "",
        hint: String = "",
        clickable: Boolean = true,
        editable: Boolean = false,
        pwd: Boolean = false,
        bounds: NodeBounds = NodeBounds(100, 100 + i * 100, 500, 180 + i * 100),
    ) = UiNode(i, key, "android.widget.Button", text, desc, supp, "", hint, bounds, clickable, editable, false, false, false, false, pwd)

    private class BridgeStub(
        var cur: UiSnapshot,
        var next: UiSnapshot = cur,
        var dispatchOk: Boolean = true,
    ) : PhoneEngine.DeviceBridge {
        var acted = 0
        override suspend fun snapshot(): UiSnapshot = cur
        override suspend fun tapNode(node: UiNode, screenW: Int, screenH: Int): Boolean { acted++; cur = next; return dispatchOk }
        override suspend fun typeText(node: UiNode, text: String): Boolean { acted++; cur = next; return dispatchOk }
        override suspend fun scroll(direction: ScrollDirection, screenW: Int, screenH: Int): Boolean { acted++; cur = next; return dispatchOk }
        override suspend fun globalNav(nav: NavAction): Boolean { acted++; cur = next; return dispatchOk }
        override suspend fun openIntent(intent: ScreenAction.OpenIntent): Boolean { acted++; cur = next; return dispatchOk }
        override suspend fun showGuideHighlight(node: UiNode, spokenInstruction: String) { acted++ }
        override suspend fun speak(message: String) = Unit
    }

    @Test
    fun uiModelsAndSerializerHandleAllFallbackChainsAndOversizedTrees() {
        assertEquals("[PASSWORD_FIELD]", n(0, text = "pw", pwd = true).effectiveLabel)
        assertEquals("Desc", n(1, desc = "Desc").effectiveLabel)
        assertEquals("Supp", n(2, supp = "Supp").effectiveLabel)
        assertEquals("Hint", n(3, hint = "Hint").effectiveLabel)
        assertEquals("", n(4).effectiveLabel)

        val sparse = UiSnapshot(1, "com.game", 1080, 2400, nodes = listOf(n(0, clickable = false)))
        assertTrue(sparse.isSparseForVision)

        // 500-node tree gets capped at MAX_SERIALIZED_NODES (120)
        val hugeNodes = (0 until 500).map { n(it, text = "item $it") }
        val bigSnap = UiSnapshot(2, "com.list", 1080, 2400, nodes = hugeNodes)
        val serialized = UiTreeSerializer.serialize(bigSnap)
        assertFalse(serialized.contains("item 499"))
        assertTrue(serialized.contains("item 0"))
    }

    @Test
    fun localIntentRouterCoversRemainingModesTimesAndEdgeCases() {
        assertEquals(LocalIntentRouter.LocalCommand.PauseNow, LocalIntentRouter.parse("wait"))
        assertEquals(LocalIntentRouter.LocalCommand.ResumeNow, LocalIntentRouter.parse("continue"))
        assertEquals(LocalIntentRouter.LocalCommand.GoHome, LocalIntentRouter.parse("home screen"))
        assertEquals(LocalIntentRouter.LocalCommand.ShowRecents, LocalIntentRouter.parse("recents"))
        assertEquals(LocalIntentRouter.LocalCommand.SwitchMode(AgentMode.ASK), LocalIntentRouter.parse("ask mode"))
        assertEquals(LocalIntentRouter.LocalCommand.SwitchMode(AgentMode.DO), LocalIntentRouter.parse("do mode"))
        assertEquals(LocalIntentRouter.LocalCommand.SetTimerSeconds(7200), LocalIntentRouter.parse("timer 2 hours"))
        assertEquals(LocalIntentRouter.LocalCommand.SetTimerSeconds(30), LocalIntentRouter.parse("timer 30 sec"))
        assertEquals(LocalIntentRouter.LocalCommand.SetAlarm(0, 15), LocalIntentRouter.parse("alarm 12:15 am"))
        assertEquals(LocalIntentRouter.LocalCommand.SetAlarm(14, 0), LocalIntentRouter.parse("alarm 2 pm"))
        assertEquals(LocalIntentRouter.LocalCommand.OpenAppByName("clock"), LocalIntentRouter.parse("open clock"))
        assertNull(LocalIntentRouter.parse("   "))
        assertNull(LocalIntentRouter.parse("random sentence with no intent"))
    }

    @Test
    fun freshnessGuardCoversPackageFlagSecurePasswordCollapsedAndUniqueFallback() {
        val target = n(0, key = "k0", text = "Next")
        assertTrue(FreshnessGuard.verifyTargetStillValid("com.a", target, UiSnapshot(2, "com.b", 1080, 2400, nodes = listOf(target))) is FreshnessGuard.CheckResult.Stale)
        assertTrue(FreshnessGuard.verifyTargetStillValid("com.a", target, UiSnapshot(2, "com.a", 1080, 2400, isFlagSecure = true, nodes = listOf(target))) is FreshnessGuard.CheckResult.Stale)
        assertTrue(FreshnessGuard.verifyTargetStillValid("com.a", target, UiSnapshot(2, "com.a", 1080, 2400, nodes = listOf(target.copy(password = true)))) is FreshnessGuard.CheckResult.Stale)
        assertTrue(FreshnessGuard.verifyTargetStillValid("com.a", target, UiSnapshot(2, "com.a", 1080, 2400, nodes = listOf(target.copy(bounds = NodeBounds(0, 0, 0, 0))))) is FreshnessGuard.CheckResult.Stale)
        assertTrue(FreshnessGuard.verifyTargetStillValid("com.a", target, UiSnapshot(2, "com.a", 1080, 2400, nodes = listOf(target.copy(nodeKey = "newKey")))) is FreshnessGuard.CheckResult.Fresh)
        assertTrue(FreshnessGuard.verifyTargetStillValid("com.a", target, UiSnapshot(2, "com.a", 1080, 2400, nodes = emptyList())) is FreshnessGuard.CheckResult.Stale)
    }

    @Test
    fun phoneEngineCoversSpeakCancelScrollNavTypeGuideDispatchFailAndUnconfirmed() = runTest {
        val s1 = UiSnapshot(1, "com.safe.app", 1080, 2400, nodes = listOf(n(0, text = "Search", editable = true)))
        val s2 = UiSnapshot(2, "com.safe.app", 1080, 2400, nodes = listOf(n(0, text = "Results", editable = false)))

        val b1 = BridgeStub(s1, s2)
        val engine = PhoneEngine(b1)
        engine.startNewGoal()

        assertTrue(engine.executeStep("g", AgentMode.DO, ScreenAction.SpeakOnly("hi")) is StepOutcome.Verified)
        assertTrue(engine.executeStep("g", AgentMode.DO, ScreenAction.TypeText(0, "hello")) is StepOutcome.Verified)
        b1.cur = s1
        assertTrue(engine.executeStep("g", AgentMode.DO, ScreenAction.Scroll(ScrollDirection.DOWN)) is StepOutcome.Verified)
        b1.cur = s1
        assertTrue(engine.executeStep("g", AgentMode.DO, ScreenAction.GlobalNav(NavAction.BACK)) is StepOutcome.Verified)
        b1.cur = s1
        assertTrue(engine.executeStep("g", AgentMode.DO, ScreenAction.GuideHighlight(0, "Look")) is StepOutcome.Guided)

        // Dispatch failed
        val bFail = BridgeStub(s1, s1, dispatchOk = false)
        assertTrue(PhoneEngine(bFail).executeStep("g", AgentMode.DO, ScreenAction.Scroll(ScrollDirection.UP)) is StepOutcome.RefusedStaleOrLoop)

        // Unconfirmed when screen unchanged
        val bSame = BridgeStub(s1, s1)
        assertTrue(PhoneEngine(bSame).executeStep("g", AgentMode.DO, ScreenAction.Scroll(ScrollDirection.LEFT)) is StepOutcome.Unconfirmed)

        // Cancel stops immediately
        engine.cancelRun()
        assertTrue(engine.executeStep("g", AgentMode.DO, ScreenAction.Scroll(ScrollDirection.DOWN)) is StepOutcome.Blocked)

        // Layer 2 HAND_TO_USER & GUIDE_ONLY
        val handGate = object : PhoneEngine.SecondarySafetyGate {
            override suspend fun evaluate(userGoal: String, snapshot: UiSnapshot, proposedAction: ScreenAction, targetNode: UiNode?, isTainted: Boolean) =
                PhoneEngine.SecondaryVerdict(PhoneEngine.SecondaryAction.HAND_TO_USER, "H", "hand")
        }
        assertTrue(PhoneEngine(BridgeStub(s1), secondaryGate = handGate).executeStep("g", AgentMode.DO, ScreenAction.TapNode(0)) is StepOutcome.HandedToUser)

        val guideGate = object : PhoneEngine.SecondarySafetyGate {
            override suspend fun evaluate(userGoal: String, snapshot: UiSnapshot, proposedAction: ScreenAction, targetNode: UiNode?, isTainted: Boolean) =
                PhoneEngine.SecondaryVerdict(PhoneEngine.SecondaryAction.GUIDE_ONLY, "G", "guide")
        }
        assertTrue(PhoneEngine(BridgeStub(s1), secondaryGate = guideGate).executeStep("g", AgentMode.DO, ScreenAction.TapNode(0)) is StepOutcome.Guided)
    }

    @Test
    fun accessibilityServiceLifecycleAndOversizedSetTextRefusal() {
        val svc = Robolectric.buildService(AegisAccessibilityService::class.java).create().get()
        AegisAccessibilityService::class.java.getDeclaredMethod("onServiceConnected").apply {
            isAccessible = true
            invoke(svc)
        }
        assertNotNull(AegisAccessibilityService.instance)
        svc.markActive()
        assertFalse(svc.checkIdleTimeout())
        val snap = svc.captureSnapshot()
        assertTrue(snap.hasUnreadableWindow) // no active window in headless Robolectric
        assertFalse(svc.performSetText(NodeBounds(0, 0, 100, 100), "x".repeat(6000)))
        svc.onInterrupt()
        svc.onUnbind(null)
        assertNull(AegisAccessibilityService.instance)
    }

    @Test
    fun cycle3EngineHardeningRegressions() = runTest {
        // 1. Launching OpenIntent while foregrounded on a blocked banking app MUST hard-block
        val bankSnap = UiSnapshot(1, "com.phonepe.app", 1080, 2400, nodes = listOf(n(0, text = "Home")))
        val bankRes = PhoneEngine(BridgeStub(bankSnap)).executeStep(
            "open settings",
            AgentMode.DO,
            ScreenAction.OpenIntent(packageName = "com.android.settings", action = "android.settings.SETTINGS"),
        )
        assertTrue(bankRes is StepOutcome.Blocked)

        // 2. Approval token for TypeText("hello") cannot be swapped to TypeText("send money")
        val chatSnap = UiSnapshot(1, "com.chat.app", 1080, 2400, nodes = listOf(n(0, text = "Send", editable = true)))
        val engine = PhoneEngine(BridgeStub(chatSnap, chatSnap.copy(generationId = 2)))
        engine.startNewGoal()
        val first = engine.executeStep("say hi", AgentMode.DO, ScreenAction.TypeText(0, "hello", riskClaim = SafetyFirewall.RiskClaim.SEND))
        assertTrue(first is StepOutcome.AwaitingConfirm)
        val tok = (first as StepOutcome.AwaitingConfirm).tokenId
        val swapped = engine.executeStep("say hi", AgentMode.DO, ScreenAction.TypeText(0, "transfer 5000", riskClaim = SafetyFirewall.RiskClaim.SEND), approvedTokenId = tok)
        assertTrue(swapped is StepOutcome.RefusedStaleOrLoop)
    }
}
