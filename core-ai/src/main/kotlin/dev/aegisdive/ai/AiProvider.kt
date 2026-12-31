package dev.aegisdive.ai

import dev.aegisdive.engine.AgentMode
import dev.aegisdive.engine.ScreenAction
import dev.aegisdive.engine.UiSnapshot
import dev.aegisdive.safety.NetworkGuard
import kotlinx.serialization.Serializable

/**
 * Pluggable AI provider contracts so AegisDive works seamlessly with:
 * - Google Gemini Decision 2 (free tier: 200 RPM / 50K TPM / 10K RPD)
 * - Google Gemini Live 1 (free tier: 5 RPM / 65K TPM / 20 RPD, 70+ langs incl. Hinglish/Hindi)
 * - Google Gemini 3.5 Flash-Lite & Gemini Helium (free tier turn-based multimodal planner)
 * - Optional OpenAI-compatible self-hosted servers (Ollama / Gemma 4 / LM Studio)
 */
object AiModels {
    const val DECISION_2 = "gemini-decision-2"
    const val LIVE_1 = "gemini-live-1"
    const val FLASH_LITE = "gemini-3.5-flash-lite"
    const val HELIUM = "gemini-helium"
    const val DEFAULT_LIVE_VOICE = "Fola"
}

enum class ProviderType {
    GEMINI_FREE_OR_PAID,
    OPENAI_COMPATIBLE_CUSTOM,
    LOCAL_ONLY_OFFLINE,
}

@Serializable
data class PlannerReply(
    val spokenText: String,
    val actions: List<PlannedActionDto> = emptyList(),
    val done: Boolean = false,
    val rawModel: String = "",
)

@Serializable
data class PlannedActionDto(
    val type: String, // tap, type, scroll, nav, guide, speak
    val nodeId: Int? = null,
    val text: String? = null,
    val direction: String? = null,
    val nav: String? = null,
    val risk: String = "none", // none, change, send, delete, security, money
    val reason: String = "",
)

interface PlannerClient {
    suspend fun planNextStep(
        userGoal: String,
        mode: AgentMode,
        snapshot: UiSnapshot,
        historyDigest: List<String>,
        screenshotJpeg: ByteArray? = null,
        networkPolicy: NetworkGuard.Policy,
    ): Result<PlannerReply>
}

interface RealtimeVoiceListener {
    fun onConnected()
    fun onAudioChunk24k(pcmBytes: ByteArray)
    fun onTranscript(source: String, text: String, isFinal: Boolean)
    fun onInterrupted()
    fun onToolCall(callId: String, name: String, argsJson: String)
    fun onTurnIdle()
    fun onError(message: String)
    fun onClosed(reason: String)
}

interface RealtimeVoiceClient {
    fun connect(apiKey: String, systemInstruction: String, networkPolicy: NetworkGuard.Policy, listener: RealtimeVoiceListener)
    fun sendAudioChunk16k(pcmBytes: ByteArray)
    fun sendScreenContextText(wrappedScreenJson: String)
    fun sendImmediateTextBargeIn(text: String)
    fun sendToolResult(callId: String, name: String, resultJson: String, isError: Boolean = false)
    fun sendAudioStreamEnd()
    fun disconnect()
}

/** Tracks user's explicit acknowledgement of Google AI Studio Free Tier data terms. */
class FreeTierPrivacyConsent {
    @Volatile
    private var acknowledged: Boolean = false

    fun hasAcknowledged(): Boolean = acknowledged

    fun acknowledge() {
        acknowledged = true
    }

    fun revoke() {
        acknowledged = false
    }

    companion object {
        const val DISCLOSURE_TEXT =
            "Security Notice: Google AI Studio Free Tier prompts may be used to improve Google products and reviewed by humans. " +
                "AegisDive redacts OTPs, PINs, cards, UPI IDs, Aadhaar/PAN, phones, and emails on-device BEFORE sending, " +
                "hard-blocks banking/UPI apps, and sends store=false where supported. " +
                "For strictly private screens, use Strict Offline Mode, a Paid Tier API key, or a local Ollama/Gemma server."
    }
}
