package dev.aegisdive.app

import android.app.Application
import dev.aegisdive.ai.AiModels
import dev.aegisdive.ai.Decision2Client
import dev.aegisdive.ai.FreeTierPrivacyConsent
import dev.aegisdive.ai.GeminiLiveClient
import dev.aegisdive.ai.GeminiPlannerClient
import dev.aegisdive.ai.OpenAiCompatibleClient
import dev.aegisdive.memory.SkillStore
import dev.aegisdive.safety.ApprovalGate
import dev.aegisdive.safety.BankingBlocklist
import dev.aegisdive.safety.NetworkGuard
import dev.aegisdive.safety.RedactedAuditLogger
import dev.aegisdive.safety.SafetyFirewall
import dev.aegisdive.safety.SecretVault
import dev.aegisdive.safety.TaintTracker
import java.io.File

/**
 * Application container assembling all security-first components in-process.
 * Zero external servers, zero analytics, zero automatic clipboard access.
 */
class AegisApp : Application() {
    lateinit var secretVault: SecretVault
        private set
    lateinit var blocklist: BankingBlocklist
        private set
    lateinit var firewall: SafetyFirewall
        private set
    lateinit var approvalGate: ApprovalGate
        private set
    lateinit var taintTracker: TaintTracker
        private set
    lateinit var auditLogger: RedactedAuditLogger
        private set
    lateinit var privacyConsent: FreeTierPrivacyConsent
        private set
    lateinit var skillStore: SkillStore
        private set
    lateinit var decision2Client: Decision2Client
        private set
    lateinit var fastPlanner: GeminiPlannerClient
        private set
    lateinit var smartPlanner: GeminiPlannerClient
        private set
    lateinit var customPlanner: OpenAiCompatibleClient
        private set
    lateinit var liveClient: GeminiLiveClient
        private set

    @Volatile
    var strictOffline: Boolean = false

    @Volatile
    var allowLocalhostCustom: Boolean = false

    override fun onCreate() {
        super.onCreate()
        secretVault = SecretVault(this)
        blocklist = BankingBlocklist()
        firewall = SafetyFirewall(blocklist = blocklist)
        approvalGate = ApprovalGate()
        taintTracker = TaintTracker()
        auditLogger = RedactedAuditLogger(logFile = File(filesDir, "audit/aegis_audit.jsonl"))
        privacyConsent = FreeTierPrivacyConsent()
        skillStore = SkillStore(this, secretVault)

        decision2Client = Decision2Client(
            apiKeyProvider = { secretVault.getSecret(SecretVault.SLOT_GEMINI_API_KEY) },
            taintTracker = taintTracker,
        )
        fastPlanner = GeminiPlannerClient(
            apiKeyProvider = { secretVault.getSecret(SecretVault.SLOT_GEMINI_API_KEY) },
            model = AiModels.FLASH_LITE,
            taintTracker = taintTracker,
        )
        smartPlanner = GeminiPlannerClient(
            apiKeyProvider = { secretVault.getSecret(SecretVault.SLOT_GEMINI_API_KEY) },
            model = AiModels.HELIUM,
            taintTracker = taintTracker,
        )
        customPlanner = OpenAiCompatibleClient(
            baseUrlProvider = { secretVault.getSecret(SecretVault.SLOT_CUSTOM_BASE_URL).orEmpty() },
            apiKeyProvider = { secretVault.getSecret(SecretVault.SLOT_OPENAI_COMPAT_API_KEY) },
            taintTracker = taintTracker,
        )
        liveClient = GeminiLiveClient()
    }

    fun currentNetworkPolicy(): NetworkGuard.Policy = NetworkGuard.Policy(
        strictOffline = strictOffline,
        allowLocalhostCustomEndpoint = allowLocalhostCustom,
    )
}
