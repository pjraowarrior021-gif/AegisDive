package dev.aegisdive.safety

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Random
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

class SafetyFuzzAndEdgeTest {

    @Test
    fun piiRedactorResistsReDoSAndHandlesOversizedAndUnicodePayloads() {
        // 150 KB adversarial repeated digits / spaces / @ symbols (ReDoS guard)
        val adv = ("1234-5678-".repeat(8000) + "a@b.c ".repeat(4000) + "OTP: " + "9".repeat(5000)).take(180_000)
        val startMs = System.currentTimeMillis()
        val r = PiiRedactor.redact(adv)
        val elapsedMs = System.currentTimeMillis() - startMs
        assertTrue("ReDoS guard exceeded 2000ms: ${elapsedMs}ms", elapsedMs < 2000L)
        assertTrue(r.text.length <= PiiRedactor.MAX_INPUT_LEN + 5000)

        // Truncates payloads > MAX_INPUT_LEN
        val huge = "safe ".repeat(50_000) // 250 KB
        assertTrue(PiiRedactor.redact(huge).text.length <= PiiRedactor.MAX_INPUT_LEN)

        // Randomized seeded fuzzing: 200 synthetic Indian UPI/PAN/OTP combos
        val rng = Random(42L)
        repeat(200) {
            val otp = 100000 + rng.nextInt(899999)
            val vpa = "user${rng.nextInt(9999)}@ybl"
            val input = "Namaste OTP hai $otp aur bhejo $vpa"
            val out = PiiRedactor.redact(input).text
            assertFalse("Fuzz OTP leaked: $otp in $out", out.contains(otp.toString()))
            assertFalse("Fuzz VPA leaked: $vpa in $out", out.contains(vpa))
        }

        // Empty / benign / high-risk detection branches
        assertEquals("", PiiRedactor.redact("").text)
        assertFalse(PiiRedactor.containsHighRiskSecret(""))
        assertFalse(PiiRedactor.containsHighRiskSecret("Open Display settings"))
        assertTrue(PiiRedactor.containsHighRiskSecret("AIza" + "A".repeat(30)))
        assertTrue(PiiRedactor.containsHighRiskSecret("PAN ABCDE1234F"))
        assertTrue(PiiRedactor.containsHighRiskSecret("Card 4532015112830366"))
        assertFalse(PiiRedactor.passesLuhn("12345"))
        assertFalse(PiiRedactor.passesLuhn("453201511283036A"))
    }

    @Test
    fun bankingBlocklistHandlesAllHeuristicsAndInvalidInputs() {
        val bl = BankingBlocklist()
        assertNull(bl.isBlocked(null))
        assertNull(bl.isBlocked("   "))
        assertNotNull(bl.isBlocked("com.sbi.newfutureapp"))
        assertNotNull(bl.isBlocked("com.example.netbanking"))
        assertFalse(bl.addUserPackage("no-dot"))
        assertFalse(bl.addUserPackage("a.b!bad"))
        assertFalse(bl.addUserPackage("com." + "x".repeat(160)))
        assertTrue(bl.addUserPackage("com.test.customwallet"))
        assertEquals(1, bl.userPackages().size)
        assertTrue(bl.removeUserPackage("com.test.customwallet"))
        assertFalse(bl.removeUserPackage("com.test.customwallet"))
    }

    @Test
    fun approvalGateConcurrentSingleUseRaceAllowsExactlyOneWinner() {
        val gate = ApprovalGate()
        val fp = ApprovalGate.ActionFingerprint("com.app", "TAP", "Send", "0,0,10,10", "h")
        val approval = gate.issue(fp, "Send?", "SEND")

        val threads = 20
        val pool = Executors.newFixedThreadPool(threads)
        val latch = CountDownLatch(1)
        val done = CountDownLatch(threads)
        val winners = AtomicInteger(0)

        repeat(threads) {
            pool.submit {
                latch.await()
                if (gate.consumeIfValid(approval.tokenId, fp) == ApprovalGate.ConsumptionResult.APPROVED) {
                    winners.incrementAndGet()
                }
                done.countDown()
            }
        }
        latch.countDown()
        done.await()
        pool.shutdown()

        assertEquals("Single-use token MUST allow exactly 1 concurrent winner", 1, winners.get())
        assertEquals(0L, approval.remainingMs(approval.expiresAtMs + 1000))
        gate.deny("nonexistent")
        gate.clearAll()
        gate.pruneExpired()
    }

    @Test
    fun safetyFirewallCoversEveryBranchIncludingRateWindowExpiry() {
        var now = 0L
        val fw = SafetyFirewall(maxActionsPerMinute = 2, maxStepsPerRun = 2, clockMs = { now })

        // Virtual container
        val vc = fw.evaluate(SafetyFirewall.ScreenContext("com.lbe.parallel.space"))
        assertEquals(SafetyFirewall.Verdict.HARD_BLOCK, vc.verdict)

        // Unreadable window
        assertEquals(SafetyFirewall.Verdict.HAND_TO_USER, fw.evaluate(SafetyFirewall.ScreenContext("com.ok.app", hasUnreadableWindow = true)).verdict)

        // Max steps
        assertEquals(SafetyFirewall.Verdict.HARD_BLOCK, fw.evaluate(SafetyFirewall.ScreenContext("com.ok.app", stepIndex = 2)).verdict)

        // Security action -> REQUIRE_CONFIRM
        assertEquals(SafetyFirewall.Verdict.REQUIRE_CONFIRM, fw.evaluate(SafetyFirewall.ScreenContext("com.android.settings", targetLabel = "Factory reset")).verdict)

        // Model money claim -> HAND_TO_USER
        assertEquals(SafetyFirewall.Verdict.HAND_TO_USER, fw.evaluate(SafetyFirewall.ScreenContext("com.ok.app", modelRiskClaim = SafetyFirewall.RiskClaim.MONEY)).verdict)

        // Untainted user_authorized send -> ALLOW
        assertEquals(
            SafetyFirewall.Verdict.ALLOW,
            fw.evaluate(SafetyFirewall.ScreenContext("com.chat.app", targetLabel = "Send", actionType = SafetyFirewall.ActionType.TAP, modelClaimsUserAuthorized = true, isTainted = false)).verdict,
        )

        // Secret typing blocked
        assertEquals(
            SafetyFirewall.Verdict.HAND_TO_USER,
            fw.evaluate(SafetyFirewall.ScreenContext("com.ok.app", targetLabel = "OTP is 123456", actionType = SafetyFirewall.ActionType.TYPE_TEXT)).verdict,
        )

        // Screen containing secret disables screenshot
        assertFalse(fw.evaluate(SafetyFirewall.ScreenContext("com.ok.app", visibleTexts = listOf("PAN ABCDE1234F"))).allowsScreenshot)

        // Rate limit resets after 60s window
        fw.recordExecutedAction(); now += 1000
        fw.recordExecutedAction(); now += 1000
        assertEquals(SafetyFirewall.Verdict.HARD_BLOCK, fw.evaluate(SafetyFirewall.ScreenContext("com.ok.app")).verdict)
        now += 65_000
        assertEquals(SafetyFirewall.Verdict.ALLOW, fw.evaluate(SafetyFirewall.ScreenContext("com.ok.app")).verdict)
        fw.resetRateLimit()
    }

    @Test
    fun networkGuardBlocksAllSsrfSchemesAndMalformedUrls() {
        val custom = NetworkGuard.Policy(strictOffline = false, allowLocalhostCustomEndpoint = true)
        listOf(
            "not a url :::",
            "ftp://example.com",
            "file:///etc/passwd",
            "http://example.com",
            "https://10.0.0.1/x",
            "https://172.16.0.5/x",
            "https://192.168.0.1/x",
            "https://169.254.169.254/latest",
            "https://0.0.0.0/x",
            "http://evil.example.com",
            "ftp://127.0.0.1",
            "https://evil.example.com",
        ).forEach { bad ->
            val enforceAllow = bad == "https://evil.example.com"
            var threw = false
            try {
                NetworkGuard.requireAllowedEndpoint(bad, custom, enforceDefaultAllowlist = enforceAllow)
            } catch (_: Exception) {
                threw = true
            }
            assertTrue("Expected NetworkGuard to block: $bad", threw)
        }
        assertTrue(NetworkGuard.requireAllowedEndpoint("wss://generativelanguage.googleapis.com/ws", custom).startsWith("wss://"))
    }

    @Test
    fun auditLoggerRotatesAndClearsSafely() {
        val tmp = File.createTempFile("aegis_ring", ".jsonl")
        try {
            val logger = RedactedAuditLogger(logFile = tmp, maxEntries = 3)
            repeat(5) { i -> logger.log("E", "pkg$i", "DO", "ALLOW", "OK", "msg$i", false) }
            assertEquals(3, logger.recentEntries(10).size)
            assertEquals("msg4", logger.recentEntries(1).first().message)
            logger.clear()
            assertEquals(0, logger.recentEntries(10).size)
            assertFalse(tmp.exists())
        } finally {
            tmp.delete()
        }
    }

    @Test
    fun taintTrackerIgnoresDirectUserSources() {
        val t = TaintTracker()
        t.markTainted(TaintTracker.TaintSource.DIRECT_USER_VOICE)
        t.markTainted(TaintTracker.TaintSource.DIRECT_USER_TEXT)
        assertFalse(t.isTainted)
        t.markTainted(TaintTracker.TaintSource.NOTIFICATION)
        assertTrue(t.isTainted)
        assertEquals(1, t.taintSources().size)
        t.resetForNewUserGoal()
        assertFalse(t.isTainted)
    }

    @Test
    fun cycle3HardeningRegressionsHold() {
        // NetworkGuard userinfo spoofing, CGNAT, numeric/hex/short IPv4, bracketed IPv6 loopback
        val custom = NetworkGuard.Policy(strictOffline = false, allowLocalhostCustomEndpoint = true)
        listOf(
            "https://evil.example@generativelanguage.googleapis.com/v1",
            "https://100.64.0.1/api",
            "https://2130706433/admin",
            "https://0x7f000001/admin",
            "https://127.1/admin",
            "https://0177.0.0.1/admin",
        ).forEach { bad ->
            var threw = false
            try {
                NetworkGuard.requireAllowedEndpoint(bad, custom, enforceDefaultAllowlist = false)
            } catch (_: NetworkGuard.UnsafeEndpointException) {
                threw = true
            }
            assertTrue("Expected NetworkGuard to reject: $bad", threw)
        }
        assertEquals("http://[::1]:11434", NetworkGuard.requireAllowedEndpoint("http://[::1]:11434", custom, enforceDefaultAllowlist = false))

        // ApprovalGate length-prefixed fingerprint prevents delimiter collision
        val fp1 = ApprovalGate.ActionFingerprint("com.a", "b|c", "d", "0,0,1,1", "h")
        val fp2 = ApprovalGate.ActionFingerprint("com.a", "b", "c|d", "0,0,1,1", "h")
        assertTrue(fp1.digest() != fp2.digest())

        // ApprovalGate caps pending map size at MAX_PENDING_APPROVALS
        val gate = ApprovalGate()
        val first = gate.issue(fp1, "r0", "LOW")
        repeat(ApprovalGate.MAX_PENDING_APPROVALS + 5) { i ->
            gate.issue(fp1.copy(targetLabel = "lbl$i"), "r$i", "LOW")
        }
        assertEquals(ApprovalGate.ConsumptionResult.DENIED_NOT_FOUND_OR_USED, gate.consumeIfValid(first.tokenId, fp1))

        // PiiRedactor.containsHighRiskSecret respects MAX_INPUT_LEN
        val hugeWithTailSecret = "safe ".repeat(45_000) + " AIzaSyTAILSECRET123456789012345"
        assertFalse(PiiRedactor.containsHighRiskSecret(hugeWithTailSecret))

        // RedactedAuditLogger redacts eventType/reasonCode and handles limit <= 0
        val logger = RedactedAuditLogger(maxEntries = 5)
        val entry = logger.log("OTP is 112233", "pkg", "DO", "ALLOW", "PAN ABCDE1234F", "ok", false)
        assertFalse(entry.eventType.contains("112233"))
        assertFalse(entry.reasonCode.contains("ABCDE1234F"))
        assertTrue(logger.recentEntries(0).isEmpty())
        assertTrue(logger.recentEntries(-5).isEmpty())
    }
}
