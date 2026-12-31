package dev.aegisdive.engine

import dev.aegisdive.safety.SafetyFirewall
import kotlinx.serialization.Serializable
import java.security.MessageDigest

@Serializable
enum class AgentMode {
    /** Autonomous execution with safety gates and confirmation cards. */
    DO,
    /** Skydive-style teacher: draws pulsing rings & speaks steps without tapping. */
    GUIDE,
    /** Read-only Q&A about what is currently visible on screen. */
    ASK,
}

@Serializable
data class NodeBounds(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
) {
    val width: Int get() = (right - left).coerceAtLeast(0)
    val height: Int get() = (bottom - top).coerceAtLeast(0)
    val centerX: Int get() = left + width / 2
    val centerY: Int get() = top + height / 2
    val isValid: Boolean get() = width > 0 && height > 0
    fun asKey(): String = "$left,$top,$right,$bottom"
}

@Serializable
data class UiNode(
    val index: Int,
    val nodeKey: String,
    val className: String,
    val text: String = "",
    val contentDescription: String = "",
    /** Android 16 / Chrome 159 supplemental description fallback for unnamed form controls. */
    val supplementalDescription: String = "",
    val viewId: String = "",
    val hintText: String = "",
    val bounds: NodeBounds,
    val clickable: Boolean = false,
    val editable: Boolean = false,
    val scrollable: Boolean = false,
    val checkable: Boolean = false,
    val checked: Boolean = false,
    val focused: Boolean = false,
    val password: Boolean = false,
    val inputTypeHint: String = "",
) {
    /** Effective display label choosing text -> contentDescription -> supplementalDescription -> hint. */
    val effectiveLabel: String
        get() = when {
            password -> "[PASSWORD_FIELD]"
            text.isNotBlank() -> text.trim()
            contentDescription.isNotBlank() -> contentDescription.trim()
            supplementalDescription.isNotBlank() -> supplementalDescription.trim()
            hintText.isNotBlank() -> hintText.trim()
            else -> ""
        }

    val isInteractive: Boolean
        get() = clickable || editable || scrollable || checkable
}

@Serializable
data class UiSnapshot(
    val generationId: Long,
    val packageName: String,
    val screenWidth: Int,
    val screenHeight: Int,
    val isFlagSecure: Boolean = false,
    val hasUnreadableWindow: Boolean = false,
    val nodes: List<UiNode>,
    val capturedAtMs: Long = System.currentTimeMillis(),
) {
    val screenHash: String by lazy {
        val md = MessageDigest.getInstance("SHA-256")
        val sb = StringBuilder()
        sb.append(packageName).append('|').append(isFlagSecure).append('|')
        nodes.take(120).forEach { n ->
            sb.append(n.nodeKey).append(':').append(n.effectiveLabel).append(':')
                .append(n.checked).append(':').append(n.bounds.asKey()).append(';')
        }
        md.digest(sb.toString().toByteArray(Charsets.UTF_8))
            .take(12)
            .joinToString("") { "%02x".format(it) }
    }

    val isSparseForVision: Boolean
        get() {
            val meaningful = nodes.count { it.effectiveLabel.isNotBlank() || it.isInteractive }
            return meaningful < 3
        }
}

sealed class ScreenAction {
    data class TapNode(
        val targetNodeIndex: Int,
        val expectedLabel: String = "",
        val riskClaim: SafetyFirewall.RiskClaim = SafetyFirewall.RiskClaim.NONE,
        val modelClaimsUserAuthorized: Boolean = false,
        val reason: String = "",
    ) : ScreenAction()

    data class TypeText(
        val targetNodeIndex: Int,
        val textToType: String,
        val riskClaim: SafetyFirewall.RiskClaim = SafetyFirewall.RiskClaim.NONE,
        val modelClaimsUserAuthorized: Boolean = false,
        val reason: String = "",
    ) : ScreenAction()

    data class Scroll(
        val direction: ScrollDirection,
        val reason: String = "",
    ) : ScreenAction()

    data class GlobalNav(val nav: NavAction) : ScreenAction()

    data class OpenIntent(
        val packageName: String? = null,
        val action: String,
        val uri: String? = null,
        val extras: Map<String, String> = emptyMap(),
        val label: String = "",
    ) : ScreenAction()

    data class GuideHighlight(
        val targetNodeIndex: Int,
        val spokenInstruction: String,
    ) : ScreenAction()

    data class SpeakOnly(val message: String) : ScreenAction()
}

enum class ScrollDirection { UP, DOWN, LEFT, RIGHT }
enum class NavAction { HOME, BACK, RECENTS, DISMISS_KEYBOARD }

sealed class StepOutcome {
    data class Verified(val message: String, val afterSnapshot: UiSnapshot) : StepOutcome()
    data class Unconfirmed(val message: String, val afterSnapshot: UiSnapshot) : StepOutcome()
    data class Guided(val target: UiNode, val spokenInstruction: String) : StepOutcome()
    data class AwaitingConfirm(
        val tokenId: String,
        val targetBounds: NodeBounds?,
        val reason: String,
        val riskLabel: String,
    ) : StepOutcome()
    data class HandedToUser(val reasonCode: String, val message: String) : StepOutcome()
    data class Blocked(val reasonCode: String, val message: String) : StepOutcome()
    data class RefusedStaleOrLoop(val reasonCode: String, val message: String) : StepOutcome()
}
