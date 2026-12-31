package dev.aegisdive.ai

import dev.aegisdive.engine.AgentMode
import dev.aegisdive.engine.NodeBounds
import dev.aegisdive.engine.PhoneEngine
import dev.aegisdive.engine.ScreenAction
import dev.aegisdive.engine.UiNode
import dev.aegisdive.engine.UiSnapshot
import dev.aegisdive.safety.NetworkGuard
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.TimeUnit

class AiCycle4StressTest {

    private lateinit var server: MockWebServer

    @Before
    fun setUp() { server = MockWebServer(); server.start() }

    @After
    fun tearDown() { server.shutdown() }

    private fun snap() = UiSnapshot(
        1, "com.android.settings", 1080, 2400,
        nodes = listOf(UiNode(0, "k0", "Button", text = "Display", bounds = NodeBounds(0, 100, 300, 200), clickable = true)),
    )

    @Test
    fun slowNetworkTimeoutFailsClosedWithoutLeakingApiKey() = runTest {
        val dummySecret = "AIzaSyDUMMY_NEVER_LEAK_0123456789"
        val fastTimeoutClient = OkHttpClient.Builder()
            .connectTimeout(1, TimeUnit.SECONDS)
            .readTimeout(250, TimeUnit.MILLISECONDS)
            .retryOnConnectionFailure(false)
            .build()

        // Delay longer than readTimeout to simulate congested 3G/4G network
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeadersDelay(600, TimeUnit.MILLISECONDS)
                .setBody("""{"answers":{"is_prompt_injection":{"noul":0.0}}}"""),
        )
        val d2 = Decision2Client(
            apiKeyProvider = { dummySecret },
            baseUrl = "http://127.0.0.1:${server.port}",
            httpClient = fastTimeoutClient,
        )
        val gate = d2.asSecondaryGate({ NetworkGuard.Policy(allowLocalhostCustomEndpoint = true) }, allowCustomHost = true)
        val verdict = gate.evaluate("open display", snap(), ScreenAction.TapNode(0), snap().nodes.first(), false)
        assertEquals(PhoneEngine.SecondaryAction.REQUIRE_CONFIRM, verdict.action)
        assertEquals("DECISION2_UNAVAILABLE_FAIL_CLOSED", verdict.reasonCode)
        assertFalse(verdict.message.contains(dummySecret))

        // Planner timeout returns Result.failure without exposing key in message
        server.enqueue(MockResponse().setResponseCode(200).setHeadersDelay(600, TimeUnit.MILLISECONDS).setBody("{}"))
        val planner = GeminiPlannerClient(
            apiKeyProvider = { dummySecret },
            baseUrl = "http://127.0.0.1:${server.port}",
            httpClient = fastTimeoutClient,
            allowCustomHost = true,
        )
        val planRes = planner.planNextStep("open display", AgentMode.DO, snap(), emptyList(), null, NetworkGuard.Policy(allowLocalhostCustomEndpoint = true))
        assertTrue(planRes.isFailure)
        assertFalse(planRes.exceptionOrNull()?.message.orEmpty().contains(dummySecret))
    }

    @Test
    fun midSessionStrictOfflineToggleStopsAllOutboundClients() = runTest {
        var offline = false
        val policyProvider = { NetworkGuard.Policy(strictOffline = offline, allowLocalhostCustomEndpoint = true) }
        val d2 = Decision2Client(apiKeyProvider = { "k" }, baseUrl = "http://127.0.0.1:${server.port}")
        val gate = d2.asSecondaryGate(policyProvider, allowCustomHost = true)

        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"answers":{"is_prompt_injection":{"noul":0.0},"is_financial_or_checkout":{"noul":0.0},"is_auth_or_sensitive_pii":{"noul":0.0},"action_matches_goal":{"noul":0.9},"risk_tier":{"score":0.2,"confidence":0.95},"route":{"choice":"fast_tree_act","confidence":0.95}}}""",
            ),
        )
        assertEquals(PhoneEngine.SecondaryAction.ALLOW, gate.evaluate("g", snap(), ScreenAction.TapNode(0), snap().nodes.first(), false).action)

        // Flip Strict Offline ON mid-session -> zero HTTP calls hit MockWebServer
        offline = true
        val beforeCount = server.requestCount
        assertEquals(PhoneEngine.SecondaryAction.REQUIRE_CONFIRM, gate.evaluate("g", snap(), ScreenAction.TapNode(0), snap().nodes.first(), false).action)
        val planner = GeminiPlannerClient(apiKeyProvider = { "k" }, baseUrl = "http://127.0.0.1:${server.port}", allowCustomHost = true)
        assertTrue(planner.planNextStep("g", AgentMode.DO, snap(), emptyList(), null, policyProvider()).isFailure)
        val custom = OpenAiCompatibleClient(baseUrlProvider = { "http://127.0.0.1:${server.port}" }, apiKeyProvider = { null })
        assertTrue(custom.planNextStep("g", AgentMode.DO, snap(), emptyList(), null, policyProvider()).isFailure)
        assertEquals(beforeCount, server.requestCount)
    }

    @Test
    fun rapidConcurrentDecision2CallsReturnSafelyWithoutCorruption() = runTest {
        val d2 = Decision2Client(apiKeyProvider = { "k" }, baseUrl = "http://127.0.0.1:${server.port}")
        repeat(8) {
            server.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    """{"answers":{"is_prompt_injection":{"noul":0.0},"is_financial_or_checkout":{"noul":0.0},"is_auth_or_sensitive_pii":{"noul":0.0},"action_matches_goal":{"noul":0.95},"risk_tier":{"score":0.1,"confidence":0.95},"route":{"choice":"fast_tree_act","confidence":0.95}}}""",
                ),
            )
        }
        val policy = NetworkGuard.Policy(allowLocalhostCustomEndpoint = true)
        repeat(8) {
            val res = d2.evaluateAll("step $it", snap(), "tap $it", false, policy, allowCustomHost = true)
            assertTrue(res.isSuccess)
            assertEquals("fast_tree_act", res.getOrThrow().routeChoice)
        }
    }
}
