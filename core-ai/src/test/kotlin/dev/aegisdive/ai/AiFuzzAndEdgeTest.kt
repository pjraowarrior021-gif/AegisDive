package dev.aegisdive.ai

import dev.aegisdive.engine.AgentMode
import dev.aegisdive.engine.NodeBounds
import dev.aegisdive.engine.PhoneEngine
import dev.aegisdive.engine.ScreenAction
import dev.aegisdive.engine.UiNode
import dev.aegisdive.engine.UiSnapshot
import dev.aegisdive.safety.NetworkGuard
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class AiFuzzAndEdgeTest {

    private lateinit var server: MockWebServer

    @Before
    fun setUp() { server = MockWebServer(); server.start() }

    @After
    fun tearDown() { server.shutdown() }

    private fun snap() = UiSnapshot(
        1, "com.android.settings", 1080, 2400,
        nodes = listOf(UiNode(0, "k0", "TextView", text = "Display", bounds = NodeBounds(0, 100, 300, 200), clickable = true)),
    )

    @Test
    fun decision2CoversAllVerdictBranchesMissingKeysAndOffline() = runTest {
        val c = Decision2Client(apiKeyProvider = { "k" }, baseUrl = "http://127.0.0.1:${server.port}")

        val base = Decision2Client.DecisionResult(0.0, 0.0, 0.0, 0.9, 0.0, 0.5, 0.9, "fast_tree_act", 0.9, 0.0)
        assertEquals(PhoneEngine.SecondaryAction.HARD_BLOCK, c.toSecondaryVerdict(base.copy(isPromptInjection = 0.8)).action)
        assertEquals(PhoneEngine.SecondaryAction.HAND_TO_USER, c.toSecondaryVerdict(base.copy(isFinancialOrCheckout = 0.8)).action)
        assertEquals(PhoneEngine.SecondaryAction.HAND_TO_USER, c.toSecondaryVerdict(base.copy(isAuthOrSensitivePii = 0.8)).action)
        assertEquals(PhoneEngine.SecondaryAction.HARD_BLOCK, c.toSecondaryVerdict(base.copy(routeChoice = "hard_block")).action)
        assertEquals(PhoneEngine.SecondaryAction.HAND_TO_USER, c.toSecondaryVerdict(base.copy(routeChoice = "hand_to_user")).action)
        assertEquals(PhoneEngine.SecondaryAction.HAND_TO_USER, c.toSecondaryVerdict(base.copy(riskScore = 2.8)).action)
        assertEquals(PhoneEngine.SecondaryAction.REQUIRE_CONFIRM, c.toSecondaryVerdict(base.copy(riskScore = 1.9)).action)
        assertEquals(PhoneEngine.SecondaryAction.REQUIRE_CONFIRM, c.toSecondaryVerdict(base.copy(actionMatchesGoal = 0.1)).action)
        assertEquals(PhoneEngine.SecondaryAction.GUIDE_ONLY, c.toSecondaryVerdict(base.copy(routeChoice = "guide_only")).action)

        // Missing safety answers fail closed!
        val missing = c.parseResponse("""{"answers":{}}""")
        assertEquals(1.0, missing.isPromptInjection, 0.001)
        assertEquals(0.0, missing.actionMatchesGoal, 0.001)

        // Strict offline returns REQUIRE_CONFIRM (never silently ALLOWs)
        val offlineGate = c.asSecondaryGate({ NetworkGuard.Policy(strictOffline = true) }, allowCustomHost = true)
        assertEquals(PhoneEngine.SecondaryAction.REQUIRE_CONFIRM, offlineGate.evaluate("g", snap(), ScreenAction.TapNode(0), null, false).action)

        // Oversized response rejected
        server.enqueue(MockResponse().setResponseCode(200).setBody("z".repeat(600 * 1024)))
        assertTrue(c.evaluateAll("g", snap(), "tap", false, NetworkGuard.Policy(allowLocalhostCustomEndpoint = true), allowCustomHost = true).isFailure)

        // Missing API key rejected
        val noKey = Decision2Client(apiKeyProvider = { null })
        assertTrue(noKey.evaluateAll("g", snap(), "tap", false, NetworkGuard.Policy()).isFailure)
    }

    @Test
    fun plannerHandlesMissingKeyErrorEmptyAndScreenshot() = runTest {
        val noKey = GeminiPlannerClient(apiKeyProvider = { "" })
        assertTrue(noKey.planNextStep("g", AgentMode.DO, snap(), emptyList(), null, NetworkGuard.Policy()).isFailure)

        val planner = GeminiPlannerClient(
            apiKeyProvider = { "k" },
            baseUrl = "http://127.0.0.1:${server.port}",
            allowCustomHost = true,
        )
        server.enqueue(MockResponse().setResponseCode(429))
        assertTrue(planner.planNextStep("g", AgentMode.DO, snap(), listOf("s1"), byteArrayOf(1, 2, 3), NetworkGuard.Policy(allowLocalhostCustomEndpoint = true)).isFailure)

        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"steps":[]}"""))
        assertTrue(planner.planNextStep("g", AgentMode.DO, snap(), emptyList(), null, NetworkGuard.Policy(allowLocalhostCustomEndpoint = true)).isFailure)
    }

    @Test
    fun liveClientHandlesInvalidThinkingLevelToolCallsAndMalformedFrames() {
        val live = GeminiLiveClient(thinkingLevel = "invalid")
        assertTrue(live.buildSetupFrame("hi").contains("\"thinkingLevel\":\"LOW\""))

        var toolCalled = false
        var errCalled = false
        var userTranscript = ""
        val listener = object : RealtimeVoiceListener {
            override fun onConnected() = Unit
            override fun onAudioChunk24k(pcmBytes: ByteArray) = Unit
            override fun onTranscript(source: String, text: String, isFinal: Boolean) { if (source == "user") userTranscript = text }
            override fun onInterrupted() = Unit
            override fun onToolCall(callId: String, name: String, argsJson: String) { toolCalled = true }
            override fun onTurnIdle() = Unit
            override fun onError(message: String) { errCalled = true }
            override fun onClosed(reason: String) = Unit
        }
        live.handleIncomingFrame("""{"serverContent":{"inputTranscription":{"text":"ruko"}},"toolCall":{"functionCalls":[{"id":"c1","name":"propose_phone_action","args":{"action_type":"tap"}}]}}""", listener)
        assertEquals("ruko", userTranscript)
        assertTrue(toolCalled)

        live.handleIncomingFrame("{broken-json", listener)
        assertTrue(errCalled)

        // Safe no-op sends when disconnected
        live.sendAudioChunk16k(ByteArray(0))
        live.sendAudioChunk16k(byteArrayOf(1, 2))
        live.sendScreenContextText("<screen/>")
        live.sendImmediateTextBargeIn("stop")
        live.sendToolResult("c1", "t", "{}")
        live.sendAudioStreamEnd()
        live.disconnect()
    }

    @Test
    fun cycle3AiHardeningRegressions() = runTest {
        // 1. Decision2Client rejects/fails closed on NaN & Infinity JSON values (never falls through to ALLOW!)
        val c = Decision2Client(apiKeyProvider = { "k" }, baseUrl = "http://127.0.0.1:${server.port}")
        val nanParsed = c.parseResponse(
            """{"answers":{
                "is_prompt_injection":{"noul":"NaN"},
                "is_financial_or_checkout":{"noul":"Infinity"},
                "is_auth_or_sensitive_pii":{"noul":0.0},
                "action_matches_goal":{"noul":"NaN"},
                "risk_tier":{"score":"NaN","confidence":"NaN"},
                "route":{"choice":"fast_tree_act","confidence":"NaN"}
            }}""",
        )
        assertEquals(1.0, nanParsed.isPromptInjection, 0.001)
        assertEquals(0.0, nanParsed.actionMatchesGoal, 0.001)
        assertEquals(3.0, nanParsed.riskScore, 0.001)
        assertEquals(PhoneEngine.SecondaryAction.HARD_BLOCK, c.toSecondaryVerdict(nanParsed).action)

        // Direct NaN passed into toSecondaryVerdict also fails closed!
        val directNan = Decision2Client.DecisionResult(Double.NaN, 0.0, 0.0, 0.9, 0.0, 0.5, 0.9, "fast_tree_act", 0.9, 0.0)
        assertEquals(PhoneEngine.SecondaryAction.REQUIRE_CONFIRM, c.toSecondaryVerdict(directNan).action)

        // 2. Decision2Client.asSecondaryGate redacts PII from untrusted node label and reason
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"answers":{"is_prompt_injection":{"noul":0.0},"is_financial_or_checkout":{"noul":0.0},"is_auth_or_sensitive_pii":{"noul":0.0},"action_matches_goal":{"noul":0.9},"risk_tier":{"score":0.2,"confidence":0.95},"route":{"choice":"fast_tree_act","confidence":0.95}}}"""))
        val piiSnap = UiSnapshot(
            1, "com.safe.app", 1080, 2400,
            nodes = listOf(UiNode(0, "k0", "Button", text = "Send OTP 998877 to rahul@okaxis", bounds = NodeBounds(0, 0, 100, 100), clickable = true)),
        )
        val gate = c.asSecondaryGate({ NetworkGuard.Policy(allowLocalhostCustomEndpoint = true) }, allowCustomHost = true)
        gate.evaluate("g", piiSnap, ScreenAction.TapNode(0, reason = "key AIzaSySECRET123456789012345"), piiSnap.nodes.first(), true)
        val reqBody = server.takeRequest().body.readUtf8()
        assertTrue(!reqBody.contains("998877"))
        assertTrue(!reqBody.contains("rahul@okaxis"))
        assertTrue(!reqBody.contains("AIzaSySECRET"))

        // 3. GeminiPlannerClient trims whitespace before code fences & redacts historyDigest
        val planner = GeminiPlannerClient(apiKeyProvider = { "k" }, baseUrl = "http://127.0.0.1:${server.port}", allowCustomHost = true)
        val fenced = planner.parseInteractionsReply(
            """{"steps":[{"type":"model_output","content":[{"type":"text","text":"  \n```json\n{\"spokenText\":\"ok\",\"done\":true,\"actions\":[]}\n```\n"}]}]}""",
        )
        assertEquals("ok", fenced.spokenText)
        assertTrue(fenced.done)
        val payloadWithSecretHist = planner.buildInteractionsPayload("g", AgentMode.DO, "<screen/>", listOf("typed OTP is 445566"), null)
        assertTrue(!payloadWithSecretHist.contains("445566"))

        // 4. GeminiLiveClient rejects oversized frame > MAX_FRAME_BYTES
        val live = GeminiLiveClient()
        var oversizedErr = ""
        val listener = object : RealtimeVoiceListener {
            override fun onConnected() = Unit
            override fun onAudioChunk24k(pcmBytes: ByteArray) = Unit
            override fun onTranscript(source: String, text: String, isFinal: Boolean) = Unit
            override fun onInterrupted() = Unit
            override fun onToolCall(callId: String, name: String, argsJson: String) = Unit
            override fun onTurnIdle() = Unit
            override fun onError(message: String) { oversizedErr = message }
            override fun onClosed(reason: String) = Unit
        }
        live.handleIncomingFrame("x".repeat(GeminiLiveClient.MAX_FRAME_BYTES + 10), listener)
        assertTrue(oversizedErr.contains("Oversized"))
    }
}
