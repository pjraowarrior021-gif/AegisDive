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
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class AiExtraSecurityTest {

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

    private fun snap() = UiSnapshot(
        1, "com.android.settings", 1080, 2400,
        nodes = listOf(UiNode(0, "k0", "TextView", text = "Display", bounds = NodeBounds(0, 100, 300, 200), clickable = true)),
    )

    @Test
    fun openAiCompatibleForwardsHistoryAndHandlesAuthAndOversizedBody() = runTest {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"choices":[{"message":{"content":"{\"spokenText\":\"Ok\",\"done\":true,\"actions\":[]}"}}]}""",
            ),
        )
        val client = OpenAiCompatibleClient(
            baseUrlProvider = { "http://127.0.0.1:${server.port}" },
            apiKeyProvider = { "local-bearer-token" },
            model = "gemma-4-26b-a4b-it",
        )
        val res = client.planNextStep(
            userGoal = "check display",
            mode = AgentMode.ASK,
            snapshot = snap(),
            historyDigest = listOf("opened settings"),
            networkPolicy = NetworkGuard.Policy(allowLocalhostCustomEndpoint = true),
        ).getOrThrow()

        val req = server.takeRequest()
        assertEquals("Bearer local-bearer-token", req.getHeader("Authorization"))
        assertTrue(req.body.readUtf8().contains("opened settings"))
        assertEquals("Ok", res.spokenText)

        // Oversized >512 KB payload must be rejected before OOM
        val huge = "x".repeat(600 * 1024)
        server.enqueue(MockResponse().setResponseCode(200).setBody(huge))
        val fail = client.planNextStep(
            "goal", AgentMode.ASK, snap(), emptyList(),
            networkPolicy = NetworkGuard.Policy(allowLocalhostCustomEndpoint = true),
        )
        assertTrue(fail.isFailure)
    }

    @Test
    fun decision2LowRouteConfidenceFailsClosedToConfirm() {
        val client = Decision2Client(apiKeyProvider = { "k" })
        val lowRouteConf = Decision2Client.DecisionResult(
            isPromptInjection = 0.0,
            isFinancialOrCheckout = 0.0,
            isAuthOrSensitivePii = 0.0,
            actionMatchesGoal = 0.99,
            needsScreenshotVision = 0.0,
            riskScore = 0.2,
            riskConfidence = 0.95,
            routeChoice = "fast_tree_act",
            routeConfidence = 0.30, // Low route confidence must fail closed!
            taskVerifiedComplete = 0.0,
        )
        assertEquals(PhoneEngine.SecondaryAction.REQUIRE_CONFIRM, client.toSecondaryVerdict(lowRouteConf).action)

        val consent = FreeTierPrivacyConsent()
        assertTrue(!consent.hasAcknowledged())
        consent.acknowledge()
        assertTrue(consent.hasAcknowledged())
        consent.revoke()
        assertTrue(!consent.hasAcknowledged())
    }
}
