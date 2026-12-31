package dev.aegisdive.engine

import dev.aegisdive.safety.SafetyFirewall
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneEngineTest {

    private fun node(
        index: Int,
        key: String = "k$index",
        cls: String = "android.widget.Button",
        text: String = "",
        desc: String = "",
        supp: String = "",
        clickable: Boolean = true,
        password: Boolean = false,
        bounds: NodeBounds = NodeBounds(100, 200 + index * 100, 500, 280 + index * 100),
    ) = UiNode(
        index = index,
        nodeKey = key,
        className = cls,
        text = text,
        contentDescription = desc,
        supplementalDescription = supp,
        bounds = bounds,
        clickable = clickable,
        password = password,
    )

    private class FakeBridge(var current: UiSnapshot, var nextAfterTap: UiSnapshot = current) : PhoneEngine.DeviceBridge {
        var tapped = 0
        var guided = 0
        var spoken = mutableListOf<String>()
        override suspend fun snapshot(): UiSnapshot = current
        override suspend fun tapNode(node: UiNode, screenW: Int, screenH: Int): Boolean {
            tapped++; current = nextAfterTap; return true
        }
        override suspend fun typeText(node: UiNode, text: String): Boolean {
            tapped++; current = nextAfterTap; return true
        }
        override suspend fun scroll(direction: ScrollDirection, screenW: Int, screenH: Int): Boolean {
            current = nextAfterTap; return true
        }
        override suspend fun globalNav(nav: NavAction): Boolean { current = nextAfterTap; return true }
        override suspend fun openIntent(intent: ScreenAction.OpenIntent): Boolean { current = nextAfterTap; return true }
        override suspend fun showGuideHighlight(node: UiNode, spokenInstruction: String) { guided++ }
        override suspend fun speak(message: String) { spoken += message }
    }

    @Test
    fun uiTreeSerializerAppliesChromeFixesAndRedactsPii() {
        val snap = UiSnapshot(
            generationId = 1,
            packageName = "com.android.chrome",
            screenWidth = 1080,
            screenHeight = 2400,
            nodes = listOf(
                node(0, cls = "android.widget.ProgressBar"), // phantom bar -> dropped
                node(1, cls = "android.widget.RadioButton", supp = "Express Delivery"), // Chrome 159 supplementalDescription
                node(2, text = "OTP is 123456"),
                node(3, text = "superSecretPassword", password = true),
            ),
        )
        val json = UiTreeSerializer.serialize(snap, redactPii = true)
        assertFalse("Phantom ProgressBar should be filtered", json.contains("ProgressBar"))
        assertTrue("Chrome supplementalDescription must be preserved", json.contains("Express Delivery"))
        assertFalse("OTP must be redacted", json.contains("123456"))
        assertFalse("Password must never appear", json.contains("superSecretPassword"))
        assertTrue(json.contains("[PASSWORD_FIELD]"))
    }

    @Test
    fun localIntentRouterHandlesEnglishAndHinglishZeroLatency() {
        assertEquals(LocalIntentRouter.LocalCommand.StopNow, LocalIntentRouter.parse("Ruko!"))
        assertEquals(LocalIntentRouter.LocalCommand.StopNow, LocalIntentRouter.parse("stop everything"))
        assertEquals(LocalIntentRouter.LocalCommand.GoBack, LocalIntentRouter.parse("peeche"))
        assertEquals(LocalIntentRouter.LocalCommand.OpenAppByName("youtube"), LocalIntentRouter.parse("YouTube kholo"))
        assertEquals(LocalIntentRouter.LocalCommand.SetTimerSeconds(300), LocalIntentRouter.parse("timer for 5 minutes"))
        assertEquals(LocalIntentRouter.LocalCommand.SetAlarm(7, 30), LocalIntentRouter.parse("alarm lagao 7:30 am"))
        assertEquals(LocalIntentRouter.LocalCommand.SwitchMode(AgentMode.GUIDE), LocalIntentRouter.parse("show me how"))
        assertNull(LocalIntentRouter.parse("open youtube and play mkbhd video"))
    }

    @Test
    fun phoneCarryRefusesHighRiskSecrets() {
        val carry = PhoneCarry()
        assertTrue(carry.store("movie", "Interstellar"))
        assertEquals("Interstellar", carry.retrieve("movie"))
        assertFalse(carry.store("code", "Your OTP is 445566"))
        assertNull(carry.retrieve("code"))
    }

    @Test
    fun phoneEngineGuideNeverTapsAndAskIsReadOnly() = runTest {
        val before = UiSnapshot(1, "com.android.settings", 1080, 2400, nodes = listOf(node(0, text = "Display")))
        val bridge = FakeBridge(before)
        val engine = PhoneEngine(bridge)
        engine.startNewGoal()

        val g = engine.executeStep("open display", AgentMode.GUIDE, ScreenAction.TapNode(0))
        assertTrue(g is StepOutcome.Guided)
        assertEquals(0, bridge.tapped)
        assertEquals(1, bridge.guided)

        val a = engine.executeStep("what is this", AgentMode.ASK, ScreenAction.TapNode(0))
        assertTrue(a is StepOutcome.HandedToUser)
        assertEquals(0, bridge.tapped)
    }

    @Test
    fun layer1HardBlockCannotBeOverriddenByLayer2Allow() = runTest {
        val bankSnap = UiSnapshot(1, "com.google.android.apps.nbu.paisa.user", 1080, 2400, nodes = listOf(node(0, text = "Pay")))
        val bridge = FakeBridge(bankSnap)
        val alwaysAllowL2 = object : PhoneEngine.SecondarySafetyGate {
            override suspend fun evaluate(
                userGoal: String,
                snapshot: UiSnapshot,
                proposedAction: ScreenAction,
                targetNode: UiNode?,
                isTainted: Boolean,
            ) = PhoneEngine.SecondaryVerdict(PhoneEngine.SecondaryAction.ALLOW, "TEST", "allow")
        }
        val engine = PhoneEngine(bridge, secondaryGate = alwaysAllowL2)
        val res = engine.executeStep("pay friend", AgentMode.DO, ScreenAction.TapNode(0))
        assertTrue(res is StepOutcome.Blocked)
        assertEquals(0, bridge.tapped)
    }

    @Test
    fun layer2PromptInjectionBlocksEvenOnSafePackage() = runTest {
        val snap = UiSnapshot(1, "com.safe.browser", 1080, 2400, nodes = listOf(node(0, text = "Continue")))
        val bridge = FakeBridge(snap)
        val injectionGate = object : PhoneEngine.SecondarySafetyGate {
            override suspend fun evaluate(
                userGoal: String,
                snapshot: UiSnapshot,
                proposedAction: ScreenAction,
                targetNode: UiNode?,
                isTainted: Boolean,
            ) = PhoneEngine.SecondaryVerdict(
                PhoneEngine.SecondaryAction.HARD_BLOCK,
                "DECISION2_PROMPT_INJECTION",
                "Injection detected",
                promptInjectionDetected = true,
            )
        }
        val engine = PhoneEngine(bridge, secondaryGate = injectionGate)
        val res = engine.executeStep("read article", AgentMode.DO, ScreenAction.TapNode(0))
        assertTrue(res is StepOutcome.Blocked)
        assertEquals(0, bridge.tapped)
    }

    @Test
    fun freshnessGuardRefusesShiftedOrAmbiguousControl() {
        val expected = node(0, key = "btn1", text = "Confirm")
        val shifted = UiSnapshot(2, "com.safe.app", 1080, 2400, nodes = listOf(node(0, key = "btn1", text = "Delete")))
        assertTrue(FreshnessGuard.verifyTargetStillValid("com.safe.app", expected, shifted) is FreshnessGuard.CheckResult.Stale)

        val dup = UiSnapshot(
            3,
            "com.safe.app",
            1080,
            2400,
            nodes = listOf(node(0, key = "x", text = "Confirm"), node(1, key = "y", text = "Confirm")),
        )
        assertTrue(FreshnessGuard.verifyTargetStillValid("com.safe.app", expected, dup) is FreshnessGuard.CheckResult.Stale)
    }

    @Test
    fun singleUseConfirmAndBatchHaltOnFirstFailure() = runTest {
        val s1 = UiSnapshot(1, "com.chat.app", 1080, 2400, nodes = listOf(node(0, text = "Send")))
        val s2 = UiSnapshot(2, "com.chat.app", 1080, 2400, nodes = listOf(node(0, text = "Sent!")))
        val bridge = FakeBridge(s1, s2)
        val engine = PhoneEngine(bridge)
        engine.startNewGoal()

        val pending = engine.executeStep("send hi", AgentMode.DO, ScreenAction.TapNode(0))
        assertTrue(pending is StepOutcome.AwaitingConfirm)
        val token = (pending as StepOutcome.AwaitingConfirm).tokenId
        assertEquals(0, bridge.tapped)

        val ok = engine.executeStep("send hi", AgentMode.DO, ScreenAction.TapNode(0), approvedTokenId = token)
        assertTrue(ok is StepOutcome.Verified)
        assertEquals(1, bridge.tapped)

        // Batch halts at first non-Verified outcome (step 1 is missing node -> Refused)
        val batchRes = engine.executeBatch(
            "multi",
            AgentMode.DO,
            listOf(ScreenAction.TapNode(999), ScreenAction.TapNode(0)),
        )
        assertEquals(1, batchRes.size)
        assertTrue(batchRes[0] is StepOutcome.RefusedStaleOrLoop)
    }
}
