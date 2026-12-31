package dev.aegisdive.overlay

import dev.aegisdive.engine.AgentMode
import dev.aegisdive.engine.NodeBounds
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class OrbState(val label: String) {
    OFF("Off"),
    IDLE("Ready"),
    LISTENING("Listening"),
    THINKING("Thinking"),
    ACTING("Working"),
    GUIDE("Guide"),
    CONFIRM("Confirm"),
    BLOCKED("Blocked"),
}

data class GuidePrompt(
    val bounds: NodeBounds,
    val instruction: String,
)

data class ConfirmPrompt(
    val tokenId: String,
    val bounds: NodeBounds?,
    val reason: String,
    val riskLabel: String,
    val remainingSeconds: Int = 30,
)

data class OrbUiModel(
    val orbState: OrbState = OrbState.OFF,
    val mode: AgentMode = AgentMode.GUIDE,
    val subtitle: String = "",
    val muted: Boolean = false,
    val guidePrompt: GuidePrompt? = null,
    val confirmPrompt: ConfirmPrompt? = null,
    val saveShortcutTitle: String? = null,
)

/**
 * In-process state bus coordinating Quick Settings tile, floating orb, guide overlay,
 * confirmation pill, and main activity — zero exported IPC or broadcasts needed!
 */
object OverlayController {
    private val _uiState = MutableStateFlow(OrbUiModel())
    val uiState: StateFlow<OrbUiModel> = _uiState.asStateFlow()

    var onOrbTap: (() -> Unit)? = null
    var onOrbMuteToggle: (() -> Unit)? = null
    var onEmergencyStop: (() -> Unit)? = null
    var onConfirmDecision: ((tokenId: String, approved: Boolean) -> Unit)? = null
    var onSaveShortcutDecision: ((save: Boolean) -> Unit)? = null
    var onTileToggle: ((enabled: Boolean) -> Unit)? = null

    fun update(transform: (OrbUiModel) -> OrbUiModel) {
        _uiState.value = transform(_uiState.value)
    }

    fun setState(state: OrbState, subtitle: String = "") {
        _uiState.value = _uiState.value.copy(orbState = state, subtitle = subtitle)
    }

    fun setMode(mode: AgentMode) {
        _uiState.value = _uiState.value.copy(mode = mode)
    }

    fun showGuide(bounds: NodeBounds, instruction: String) {
        _uiState.value = _uiState.value.copy(
            orbState = OrbState.GUIDE,
            subtitle = instruction,
            guidePrompt = GuidePrompt(bounds, instruction),
        )
    }

    fun clearGuide() {
        _uiState.value = _uiState.value.copy(guidePrompt = null)
    }

    fun showConfirm(prompt: ConfirmPrompt) {
        _uiState.value = _uiState.value.copy(
            orbState = OrbState.CONFIRM,
            subtitle = prompt.reason,
            confirmPrompt = prompt,
        )
    }

    fun clearConfirm() {
        _uiState.value = _uiState.value.copy(confirmPrompt = null)
    }

    fun reset() {
        _uiState.value = OrbUiModel(mode = _uiState.value.mode)
    }
}
