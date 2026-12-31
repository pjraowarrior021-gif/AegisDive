package dev.aegisdive.ai

import dev.aegisdive.engine.AgentMode
import dev.aegisdive.engine.NodeBounds
import dev.aegisdive.engine.PhoneEngine
import dev.aegisdive.engine.UiNode
import dev.aegisdive.engine.UiSnapshot
import dev.aegisdive.safety.NetworkGuard
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.Base64

class AiClientsTest {

    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun sampleSnapshot() = UiSnapshot(
        generationId = 1,
        packageName = "com.android.settings",
        screenWidth = 1080,
        screenHeight = 2400,
        nodes = listOf(
            UiNode(0, "n0", "android.widget.TextView", text = "Dark theme", bounds = NodeBounds(0, 100, 500, 180), clickable = true),
        ),
    )

    @Test
    fun decision2UsesV1BetaHeaderAuthAndParsesZeroToOneNoul() = runTest {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "answers": {
                        "is_prompt_injection": {"type": "noul", "noul": 0.0, "confidence": 0.99},
                        "is_financial_or_checkout": {"type": "noul", "noul": 0.0, "confidence": 0.99},
                        "is_auth_or_sensitive_pii": {"type": "noul", "noul": 0.02, "confidence": 0.98},
                        "action_matches_goal": {"type": "noul", "noul": 0.97, "confidence": 0.97},
                        "needs_screenshot_vision": {"type": "noul", "noul": 0.12, "confidence": 0.88},
                        "task_verified_complete": {"type": "noul", "noul": 0.05, "confidence": 0.95},
                        "risk_tier": {"type": "score", "score": 0.8, "confidence": 0.91, "probabilities": {"0": 0.2, "1": 0.8}},
                        "route": {"type": "choice", "choice": "fast_tree_act", "confidence": 0.94, "probabilities": {"fast_tree_act": 0.94}}
                      }
                    }
                    """.trimIndent(),
                ),
        )

        val base = "http://127.0.0.1:${server.port}"
        val client = Decision2Client(apiKeyProvider = { "test-key" }, baseUrl = base)
        val res = client.evaluateAll(
            userGoal = "turn on dark theme",
            snapshot = sampleSnapshot(),
            proposedActionDescription = "TAP Dark theme",
            isTainted = false,
            networkPolicy = NetworkGuard.Policy(strictOffline = false, allowLocalhostCustomEndpoint = true),
            allowCustomHost = true,
        ).getOrThrow()

        val recorded = server.takeRequest()
        assertEquals("/v1beta/decisions", recorded.path)
        assertEquals("test-key", recorded.getHeader("x-goog-api-key"))
        assertFalse("API key must NEVER be in URL", recorded.requestUrl.toString().contains("test-key"))
        assertTrue(recorded.body.readUtf8().contains("\"model\":\"gemini-decision-2\""))

        // Decision 2 supports exact 0.0 noul (unlike Decision 1's 0.01 floor!)
        assertEquals(0.0, res.isPromptInjection, 0.0001)
        val verdict = client.toSecondaryVerdict(res)
        assertEquals(PhoneEngine.SecondaryAction.ALLOW, verdict.action)
    }

    @Test
    fun decision2FailsClosedOnBlockReasonAndServerError() = runTest {
        val client = Decision2Client(
            apiKeyProvider = { "test-key" },
            baseUrl = "http://127.0.0.1:${server.port}",
        )
        server.enqueue(
            MockResponse().setResponseCode(200)
                .setBody("""{"prompt_feedback":{"block_reason":"SAFETY"},"answers":{}}"""),
        )
        val blocked = client.evaluateAll(
            "goal", sampleSnapshot(), "tap", true,
            NetworkGuard.Policy(allowLocalhostCustomEndpoint = true), allowCustomHost = true,
        ).getOrThrow()
        assertEquals(PhoneEngine.SecondaryAction.HARD_BLOCK, client.toSecondaryVerdict(blocked).action)

        // HTTP 500 -> gate fails closed to REQUIRE_CONFIRM
        server.enqueue(MockResponse().setResponseCode(500))
        val gate = client.asSecondaryGate(
            { NetworkGuard.Policy(allowLocalhostCustomEndpoint = true) },
            allowCustomHost = true,
        )
        val v = gate.evaluate("goal", sampleSnapshot(), dev.aegisdive.engine.ScreenAction.TapNode(0), null, true)
        assertEquals(PhoneEngine.SecondaryAction.REQUIRE_CONFIRM, v.action)
    }

    @Test
    fun geminiPlannerSendsStoreFalseAndParsesFencedJson() = runTest {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """
                {
                  "steps": [
                    {
                      "type": "model_output",
                      "content": [
                        {"type": "text", "text": "```json\n{\"spokenText\":\"Dark mode khol raha hoon\",\"done\":false,\"actions\":[{\"type\":\"tap\",\"nodeId\":0,\"risk\":\"none\",\"reason\":\"open dark theme\"}]}\n```"}
                      ]
                    }
                  ]
                }
                """.trimIndent(),
            ),
        )
        val planner = GeminiPlannerClient(
            apiKeyProvider = { "test-key" },
            model = AiModels.FLASH_LITE,
            baseUrl = "http://127.0.0.1:${server.port}",
            allowCustomHost = true,
        )
        val reply = planner.planNextStep(
            userGoal = "dark mode on karo",
            mode = AgentMode.DO,
            snapshot = sampleSnapshot(),
            historyDigest = emptyList(),
            networkPolicy = NetworkGuard.Policy(allowLocalhostCustomEndpoint = true),
        ).getOrThrow()

        val req = server.takeRequest()
        assertEquals("/v1/interactions", req.path)
        val reqBody = req.body.readUtf8()
        assertTrue("store=false is mandatory", reqBody.contains("\"store\":false"))
        assertTrue("gemini-3.5-flash-lite must be used", reqBody.contains("gemini-3.5-flash-lite"))
        assertTrue("Untrusted delimiter must wrap screen data", reqBody.contains("<UNTRUSTED_ACCESSIBILITY_TREE_"))
        assertEquals("Dark mode khol raha hoon", reply.spokenText)
        assertEquals(1, reply.actions.size)
    }

    @Test
    fun geminiLiveUsesUppercaseThinkingLevelAndFiltersTinyZeroPcmChunk() {
        val live = GeminiLiveClient(voiceName = "Fola", thinkingLevel = "low")
        val setup = live.buildSetupFrame("Hi")
        assertTrue("BidiGenerateContent requires UPPERCASE thinkingLevel", setup.contains("\"thinkingLevel\":\"LOW\""))
        assertTrue(setup.contains("\"behavior\":\"NON_BLOCKING\""))
        assertTrue(setup.contains("\"voiceName\":\"Fola\""))

        val receivedAudio = mutableListOf<ByteArray>()
        var interrupted = false
        var idle = false
        val listener = object : RealtimeVoiceListener {
            override fun onConnected() = Unit
            override fun onAudioChunk24k(pcmBytes: ByteArray) { receivedAudio += pcmBytes }
            override fun onTranscript(source: String, text: String, isFinal: Boolean) = Unit
            override fun onInterrupted() { interrupted = true }
            override fun onToolCall(callId: String, name: String, argsJson: String) = Unit
            override fun onTurnIdle() { idle = true }
            override fun onError(message: String) = Unit
            override fun onClosed(reason: String) = Unit
        }

        val zero2 = Base64.getEncoder().encodeToString(byteArrayOf(0, 0))
        live.handleIncomingFrame(
            """{"serverContent":{"modelTurn":{"parts":[{"inlineData":{"mimeType":"audio/pcm;rate=24000","data":"$zero2"}}]}}}""",
            listener,
        )
        assertEquals("Leading <=4-byte zero chunk must be discarded", 0, receivedAudio.size)

        val realPcm = Base64.getEncoder().encodeToString(byteArrayOf(1, 2, 3, 4, 5, 6))
        live.handleIncomingFrame(
            """{"serverContent":{"interrupted":true,"interactionStatus":"IDLE","modelTurn":{"parts":[{"inlineData":{"mimeType":"audio/pcm;rate=24000","data":"$realPcm"}}]}}}""",
            listener,
        )
        assertTrue(interrupted)
        assertTrue(idle)
        assertEquals(1, receivedAudio.size)
        assertNull(null)
    }
}
