package dev.aegisdive.app

import android.Manifest
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.provider.AlarmClock
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.MicOff
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Security
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import dev.aegisdive.ai.AiModels
import dev.aegisdive.ai.PlannedActionDto
import dev.aegisdive.ai.RealtimeVoiceListener
import dev.aegisdive.engine.AegisAccessibilityService
import dev.aegisdive.engine.AgentMode
import dev.aegisdive.engine.LocalIntentRouter
import dev.aegisdive.engine.NavAction
import dev.aegisdive.engine.PhoneEngine
import dev.aegisdive.engine.ScreenAction
import dev.aegisdive.engine.ScrollDirection
import dev.aegisdive.engine.StepOutcome
import dev.aegisdive.engine.UiNode
import dev.aegisdive.engine.UiSnapshot
import dev.aegisdive.onboarding.FreeTierPrivacyDialog
import dev.aegisdive.onboarding.HyperOsChecklist
import dev.aegisdive.onboarding.HyperOsChecklistCard
import dev.aegisdive.onboarding.RedactedDiagnosticsCard
import dev.aegisdive.overlay.ConfirmPrompt
import dev.aegisdive.overlay.FloatingOrbService
import dev.aegisdive.overlay.OrbState
import dev.aegisdive.overlay.OverlayController
import dev.aegisdive.safety.SafetyFirewall
import dev.aegisdive.safety.SecretVault
import dev.aegisdive.voice.AudioPcmStreamer
import kotlinx.coroutines.launch

/**
 * Serene pastel-orb UI for AegisDive (inspired by the user's luminous petal-halo design):
 * - Pure soft off-white canvas (#F7F8FB) with generous negative space
 * - Minimalist top bar: single shield status pill on left, staggered 3-line menu icon on right
 * - Live 60/120 Hz breathing layered-petal halo orb displaying protected app count & mode state
 * - Floating pill command input bar + elevated 3-tile rounded icon dock (Orb / Shortcuts / Shield)
 * - Proper Android 16 / HyperOS 3 safeDrawingPadding() — zero bottom-bar overlap
 * - ZERO automatic clipboard reading (no "pasted from your clipboard" toast!)
 */
class MainActivity : ComponentActivity() {

    private lateinit var app: AegisApp
    private val audioStreamer = AudioPcmStreamer()
    @Volatile
    private var liveConnected = false

    private data class PendingApprovedRun(
        val tokenId: String,
        val userGoal: String,
        val mode: AgentMode,
        val action: ScreenAction,
    )

    private val pendingApprovedRun = java.util.concurrent.atomic.AtomicReference<PendingApprovedRun?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        app = application as AegisApp

        AegisAccessibilityService.onEmergencyPause = { reason -> stopEverything(reason) }
        OverlayController.onEmergencyStop = { stopEverything("Stopped by user") }
        OverlayController.onOrbTap = {
            if (!liveConnected) startLiveVoiceIfAllowed() else stopLiveVoice()
        }
        OverlayController.onConfirmDecision = { tokenId, approved ->
            val pending = pendingApprovedRun.getAndSet(null)
            OverlayController.clearConfirm()
            if (!approved || pending == null || pending.tokenId != tokenId) {
                app.approvalGate.deny(tokenId)
                OverlayController.setState(OrbState.IDLE, "Cancelled")
            } else {
                val svc = AegisAccessibilityService.instance
                if (svc != null) {
                    lifecycleScope.launch {
                        val engine = buildEngine(svc)
                        val res = engine.executeStep(pending.userGoal, pending.mode, pending.action, approvedTokenId = tokenId)
                        when (res) {
                            is StepOutcome.Verified -> OverlayController.setState(OrbState.IDLE, "Done")
                            is StepOutcome.Blocked -> OverlayController.setState(OrbState.BLOCKED, res.reasonCode)
                            else -> OverlayController.setState(OrbState.IDLE, "Stopped")
                        }
                    }
                }
            }
        }

        setContent {
            val colors = lightColorScheme(
                primary = Color(0xFF141518),
                onPrimary = Color.White,
                background = Color(0xFFF7F8FB),
                surface = Color.White,
                onSurface = Color(0xFF17181C),
                onSurfaceVariant = Color(0xFF7B808C),
                secondary = Color(0xFF7C83FD),
            )
            MaterialTheme(colorScheme = colors) {
                Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    AegisShell()
                }
            }
        }
    }

    private fun stopEverything(reason: String) {
        pendingApprovedRun.set(null)
        stopLiveVoice()
        app.approvalGate.clearAll()
        OverlayController.clearGuide()
        OverlayController.clearConfirm()
        OverlayController.setState(OrbState.OFF, reason)
        app.auditLogger.log(
            "STOP",
            packageName,
            OverlayController.uiState.value.mode.name,
            "STOPPED",
            "EMERGENCY_STOP",
            reason,
            app.taintTracker.isTainted,
        )
    }

    @Synchronized
    private fun stopLiveVoice() {
        audioStreamer.release()
        app.liveClient.disconnect()
        liveConnected = false
    }

    private fun startLiveVoiceIfAllowed() {
        val key = app.secretVault.getSecret(SecretVault.SLOT_GEMINI_API_KEY)
        if (app.strictOffline || key.isNullOrBlank() || !app.privacyConsent.hasAcknowledged()) {
            OverlayController.setState(OrbState.BLOCKED, "Setup key & privacy")
            return
        }
        val hasMic = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        val sysPrompt = "You are AegisDive, a calm, concise Hinglish/Hindi + English phone assistant. " +
            "Propose actions via propose_phone_action only. Never handle OTP, PIN, passwords, or UPI/payments."
        liveConnected = true
        OverlayController.setState(OrbState.LISTENING, "Listening…")
        app.liveClient.connect(
            apiKey = key,
            systemInstruction = sysPrompt,
            networkPolicy = app.currentNetworkPolicy(),
            listener = object : RealtimeVoiceListener {
                override fun onConnected() {
                    OverlayController.setState(OrbState.LISTENING, "Live • Ready")
                    if (hasMic) {
                        audioStreamer.startCapture(
                            scope = lifecycleScope,
                            onChunk = { chunk -> app.liveClient.sendAudioChunk16k(chunk) },
                            onAutoPause = { app.liveClient.sendAudioStreamEnd() },
                        )
                    }
                }

                override fun onAudioChunk24k(pcmBytes: ByteArray) {
                    audioStreamer.playChunk24k(pcmBytes)
                }

                override fun onTranscript(source: String, text: String, isFinal: Boolean) {
                    if (source == "user" && LocalIntentRouter.parse(text) is LocalIntentRouter.LocalCommand.StopNow) {
                        stopEverything("Voice stop: $text")
                        return
                    }
                    OverlayController.setState(OrbState.LISTENING, text.take(26))
                }

                override fun onInterrupted() {
                    audioStreamer.flushPlayback()
                }

                override fun onToolCall(callId: String, name: String, argsJson: String) {
                    if (name != "propose_phone_action") {
                        app.liveClient.sendToolResult(callId, name, """{"status":"rejected_unknown_tool"}""", isError = true)
                        return
                    }
                    val svc = AegisAccessibilityService.instance
                    if (svc == null) {
                        app.liveClient.sendToolResult(callId, name, """{"status":"accessibility_off"}""", isError = true)
                        return
                    }
                    lifecycleScope.launch {
                        val mapped = parseLiveToolAction(argsJson)?.let { mapAction(it) }
                        if (mapped == null) {
                            app.liveClient.sendToolResult(callId, name, """{"status":"invalid_arguments"}""", isError = true)
                            return@launch
                        }
                        val engine = buildEngine(svc)
                        val mode = OverlayController.uiState.value.mode
                        val outcome = engine.executeStep("Live voice task", mode, mapped)
                        val resJson = when (outcome) {
                            is StepOutcome.Verified -> encodeToolStatus("verified")
                            is StepOutcome.Unconfirmed -> encodeToolStatus("unconfirmed")
                            is StepOutcome.Guided -> encodeToolStatus("guided")
                            is StepOutcome.AwaitingConfirm -> {
                                pendingApprovedRun.set(PendingApprovedRun(outcome.tokenId, "Live voice task", mode, mapped))
                                OverlayController.showConfirm(ConfirmPrompt(outcome.tokenId, outcome.targetBounds, outcome.reason, outcome.riskLabel))
                                encodeToolStatus("awaiting_user_confirm")
                            }
                            is StepOutcome.HandedToUser -> encodeToolStatus("handed_to_user", outcome.reasonCode)
                            is StepOutcome.Blocked -> {
                                OverlayController.setState(OrbState.BLOCKED, outcome.reasonCode)
                                encodeToolStatus("blocked", outcome.reasonCode)
                            }
                            is StepOutcome.RefusedStaleOrLoop -> encodeToolStatus("refused", outcome.reasonCode)
                        }
                        app.liveClient.sendToolResult(callId, name, resJson)
                    }
                }

                override fun onTurnIdle() {
                    OverlayController.setState(OrbState.IDLE, "Ready")
                }

                override fun onError(message: String) {
                    stopLiveVoice()
                    OverlayController.setState(OrbState.BLOCKED, message.take(24))
                }

                override fun onClosed(reason: String) {
                    audioStreamer.stopCapture()
                    liveConnected = false
                    OverlayController.setState(OrbState.IDLE, "Ready")
                }
            },
        )
    }

    private fun toggleFloatingOrb(enable: Boolean) {
        if (enable && !Settings.canDrawOverlays(this)) {
            startActivity(
                Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    android.net.Uri.parse("package:$packageName"),
                ),
            )
            return
        }
        val intent = Intent(this, FloatingOrbService::class.java)
        if (enable) {
            startForegroundService(intent)
            OverlayController.setState(OrbState.IDLE, "Ready")
        } else {
            stopService(intent)
            OverlayController.setState(OrbState.OFF, "Off")
        }
    }

    @Composable
    private fun AegisShell() {
        val scope = rememberCoroutineScope()
        val orbState by OverlayController.uiState.collectAsState()
        val a11yState by AegisAccessibilityService.state.collectAsState()

        var activeTab by remember { mutableStateOf(DockTab.ORB) }
        var prompt by remember { mutableStateOf("") }
        var feedbackText by remember { mutableStateOf("Say it or type in Hinglish") }
        var strictOffline by remember { mutableStateOf(app.strictOffline) }
        var showPrivacyDialog by remember { mutableStateOf(false) }
        var apiKeyInput by remember { mutableStateOf("") }
        var blockPkgInput by remember { mutableStateOf("") }
        var userBlockedCount by remember { mutableStateOf(app.blocklist.userPackages().size) }
        var savedSkills by remember { mutableStateOf(app.skillStore.listAll()) }
        var auditEntries by remember { mutableStateOf(app.auditLogger.recentEntries(15)) }
        var hasKey by remember { mutableStateOf(app.secretVault.hasSecret(SecretVault.SLOT_GEMINI_API_KEY)) }
        val totalShielded = app.blocklist.allDefaultPackages().size + userBlockedCount
        val secondsSaved = remember(savedSkills) { app.skillStore.totalSecondsSaved() }

        val micLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) startLiveVoiceIfAllowed()
            else feedbackText = "Microphone denied — you can still type anytime."
        }

        val checklistItems = remember(a11yState, activeTab) {
            HyperOsChecklist.buildChecklist(this, ComponentName(this, AegisAccessibilityService::class.java))
        }

        if (showPrivacyDialog) {
            FreeTierPrivacyDialog(
                onAccept = {
                    app.privacyConsent.acknowledge()
                    strictOffline = false
                    app.strictOffline = false
                    showPrivacyDialog = false
                    feedbackText = "Cloud enabled with PII redaction + store=false"
                },
                onStayOffline = {
                    strictOffline = true
                    app.strictOffline = true
                    showPrivacyDialog = false
                    feedbackText = "Strict Offline ON (0 cloud calls)"
                },
            )
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color(0xFFF7F8FB))
                .safeDrawingPadding(),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 20.dp),
            ) {
                // Minimalist Top Bar (matches reference silhouette)
                TopBar(
                    isReady = a11yState is AegisAccessibilityService.ServiceState.Ready,
                    orbState = orbState.orbState,
                    onStatusClick = {
                        if (a11yState !is AegisAccessibilityService.ServiceState.Ready) {
                            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                        } else {
                            toggleFloatingOrb(orbState.orbState == OrbState.OFF)
                        }
                    },
                    onMenuClick = { activeTab = if (activeTab == DockTab.SHIELD) DockTab.ORB else DockTab.SHIELD },
                )

                // Center Content Area
                Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                    when (activeTab) {
                        DockTab.ORB -> HomeOrbView(
                            totalShielded = totalShielded,
                            orbState = orbState.orbState,
                            mode = orbState.mode,
                            feedbackText = feedbackText,
                            onModeSelect = { OverlayController.setMode(it) },
                            onOrbClick = {
                                if (liveConnected) {
                                    stopLiveVoice()
                                    OverlayController.setState(OrbState.IDLE, "Ready")
                                } else if (!app.privacyConsent.hasAcknowledged() && !strictOffline && hasKey) {
                                    showPrivacyDialog = true
                                } else if (ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                                    micLauncher.launch(Manifest.permission.RECORD_AUDIO)
                                } else {
                                    startLiveVoiceIfAllowed()
                                }
                            },
                        )

                        DockTab.DISCOVER -> ShortcutsView(
                            secondsSaved = secondsSaved,
                            savedSkills = savedSkills,
                            onChipRun = { chip ->
                                prompt = chip
                                activeTab = DockTab.ORB
                                scope.launch {
                                    feedbackText = runCommand(chip, orbState.mode)
                                    auditEntries = app.auditLogger.recentEntries(15)
                                    savedSkills = app.skillStore.listAll()
                                }
                            },
                            onDeleteSkill = { id ->
                                app.skillStore.deleteSkill(id)
                                savedSkills = app.skillStore.listAll()
                            },
                        )

                        DockTab.SHIELD -> ShieldSettingsView(
                            hasKey = hasKey,
                            strictOffline = strictOffline,
                            floatingOrbOn = orbState.orbState != OrbState.OFF,
                            totalShielded = totalShielded,
                            userBlockedCount = userBlockedCount,
                            apiKeyInput = apiKeyInput,
                            blockPkgInput = blockPkgInput,
                            checklistItems = checklistItems,
                            auditEntries = auditEntries,
                            onApiKeyChange = { apiKeyInput = it },
                            onSaveKey = {
                                app.secretVault.saveSecret(SecretVault.SLOT_GEMINI_API_KEY, apiKeyInput)
                                apiKeyInput = ""
                                hasKey = app.secretVault.hasSecret(SecretVault.SLOT_GEMINI_API_KEY)
                                if (hasKey && !app.privacyConsent.hasAcknowledged()) showPrivacyDialog = true
                            },
                            onForgetKeys = {
                                app.secretVault.clearAllSecrets()
                                app.privacyConsent.revoke()
                                hasKey = false
                            },
                            onToggleOffline = { off ->
                                strictOffline = off
                                app.strictOffline = off
                                if (off) stopLiveVoice()
                            },
                            onToggleFloating = { toggleFloatingOrb(it) },
                            onBlockPkgChange = { blockPkgInput = it },
                            onAddBlockedPkg = {
                                if (app.blocklist.addUserPackage(blockPkgInput)) {
                                    userBlockedCount = app.blocklist.userPackages().size
                                    blockPkgInput = ""
                                }
                            },
                            onOpenChecklistItem = { item -> item.actionIntent?.let { runCatching { startActivity(it) } } },
                            onClearAudit = {
                                app.auditLogger.clear()
                                auditEntries = emptyList()
                            },
                        )
                    }
                }

                // Floating Pill Input Bar + 3-Tile Rounded Dock (zero overlap with HyperOS 3 nav bar)
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 8.dp, bottom = 14.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    CommandPillInput(
                        value = prompt,
                        liveConnected = liveConnected,
                        onValueChange = { prompt = it },
                        onSend = {
                            val cmd = prompt.trim()
                            if (cmd.isEmpty()) return@CommandPillInput
                            prompt = ""
                            activeTab = DockTab.ORB
                            scope.launch {
                                feedbackText = runCommand(cmd, orbState.mode)
                                auditEntries = app.auditLogger.recentEntries(15)
                                savedSkills = app.skillStore.listAll()
                            }
                        },
                        onMicClick = {
                            if (liveConnected) {
                                stopLiveVoice()
                                OverlayController.setState(OrbState.IDLE, "Ready")
                            } else if (!app.privacyConsent.hasAcknowledged() && !strictOffline && hasKey) {
                                showPrivacyDialog = true
                            } else if (ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                                micLauncher.launch(Manifest.permission.RECORD_AUDIO)
                            } else {
                                startLiveVoiceIfAllowed()
                            }
                        },
                    )

                    FloatingIconDock(
                        activeTab = activeTab,
                        onSelect = { activeTab = it },
                    )
                }
            }
        }
    }

    private enum class DockTab { ORB, DISCOVER, SHIELD }

    @Composable
    private fun TopBar(
        isReady: Boolean,
        orbState: OrbState,
        onStatusClick: () -> Unit,
        onMenuClick: () -> Unit,
    ) {
        val dotColor = when {
            orbState == OrbState.BLOCKED -> Color(0xFFEF4444)
            isReady -> Color(0xFF10B981)
            else -> Color(0xFFF59E0B)
        }
        val text = when {
            orbState == OrbState.BLOCKED -> "Paused"
            isReady -> orbState.label
            else -> "Setup"
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 8.dp, bottom = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                modifier = Modifier
                    .shadow(6.dp, RoundedCornerShape(24.dp), ambientColor = Color(0x18000000), spotColor = Color(0x18000000))
                    .background(Color.White, RoundedCornerShape(24.dp))
                    .clickable(onClick = onStatusClick)
                    .padding(horizontal = 14.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(modifier = Modifier.size(8.dp).background(dotColor, CircleShape))
                Text(text = text, fontSize = 13.sp, fontWeight = FontWeight.Medium, color = Color(0xFF17181C))
            }

            // Minimalist 3-line staggered menu icon matching the reference
            Column(
                modifier = Modifier
                    .clickable(onClick = onMenuClick)
                    .padding(8.dp),
                horizontalAlignment = Alignment.End,
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Box(modifier = Modifier.width(22.dp).height(2.dp).background(Color(0xFF4B505A), RoundedCornerShape(2.dp)))
                Box(modifier = Modifier.width(16.dp).height(2.dp).background(Color(0xFF4B505A), RoundedCornerShape(2.dp)))
                Box(modifier = Modifier.width(10.dp).height(2.dp).background(Color(0xFF4B505A), RoundedCornerShape(2.dp)))
            }
        }
    }

    @Composable
    private fun HomeOrbView(
        totalShielded: Int,
        orbState: OrbState,
        mode: AgentMode,
        feedbackText: String,
        onModeSelect: (AgentMode) -> Unit,
        onOrbClick: () -> Unit,
    ) {
        Column(
            modifier = Modifier.fillMaxSize(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            PetalHaloOrb(
                countText = if (orbState == OrbState.LISTENING) "●" else "$totalShielded",
                subtitle = when (orbState) {
                    OrbState.LISTENING -> "listening live"
                    OrbState.THINKING -> "checking safety"
                    OrbState.GUIDE -> "guide active"
                    OrbState.BLOCKED -> "shield blocked"
                    else -> "apps shielded"
                },
                orbState = orbState,
                mode = mode,
                onClick = onOrbClick,
            )

            Spacer(modifier = Modifier.height(28.dp))

            // Subtle compact Guide / Do / Ask capsule switch
            Row(
                modifier = Modifier
                    .background(Color(0xFFEBEFF5), RoundedCornerShape(22.dp))
                    .padding(4.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                listOf(AgentMode.GUIDE to "Guide", AgentMode.DO to "Do", AgentMode.ASK to "Ask").forEach { (m, label) ->
                    val selected = mode == m
                    Box(
                        modifier = Modifier
                            .then(if (selected) Modifier.shadow(4.dp, RoundedCornerShape(18.dp)) else Modifier)
                            .background(if (selected) Color.White else Color.Transparent, RoundedCornerShape(18.dp))
                            .clickable { onModeSelect(m) }
                            .padding(horizontal = 20.dp, vertical = 7.dp),
                    ) {
                        Text(
                            text = label,
                            fontSize = 13.sp,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                            color = if (selected) Color(0xFF141518) else Color(0xFF6B7280),
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(14.dp))
            Text(
                text = feedbackText,
                fontSize = 13.sp,
                color = Color(0xFF7B808C),
            )
        }
    }

    /**
     * Luminous 6-layer translucent rotating petal/squircle halo orb inspired by the user's reference image.
     * Renders smoothly at 60/120 Hz on Redmi Note 14 Pro+ 5G AMOLED with zero bitmap bloat.
     */
    @Composable
    private fun PetalHaloOrb(
        countText: String,
        subtitle: String,
        orbState: OrbState,
        mode: AgentMode,
        onClick: () -> Unit,
    ) {
        val transition = rememberInfiniteTransition(label = "orb")
        val rot by transition.animateFloat(
            initialValue = 0f,
            targetValue = 360f,
            animationSpec = infiniteRepeatable(tween(durationMillis = if (orbState == OrbState.LISTENING) 14000 else 36000, easing = LinearEasing)),
            label = "rot",
        )
        val pulse by transition.animateFloat(
            initialValue = 0.96f,
            targetValue = if (orbState == OrbState.LISTENING) 1.05f else 1.015f,
            animationSpec = infiniteRepeatable(tween(durationMillis = if (orbState == OrbState.LISTENING) 950 else 2800), RepeatMode.Reverse),
            label = "pulse",
        )

        val (cLeft, cMid, cRight) = when {
            orbState == OrbState.BLOCKED -> Triple(Color(0xFFFCA5A5), Color(0xFFF87171), Color(0xFFF472B6))
            orbState == OrbState.CONFIRM || mode == AgentMode.GUIDE && orbState == OrbState.GUIDE ->
                Triple(Color(0xFFFDE68A), Color(0xFFFBBF24), Color(0xFFF9A8D4))
            orbState == OrbState.LISTENING -> Triple(Color(0xFF5EEAD4), Color(0xFF60A5FA), Color(0xFFA78BFA))
            else -> Triple(Color(0xFF7CE8DF), Color(0xFF8196F8), Color(0xFFF2B6E8)) // Exact cyan -> periwinkle -> lavender -> blush pink halo!
        }

        Box(
            modifier = Modifier
                .size(292.dp)
                .clickable(onClick = onClick),
            contentAlignment = Alignment.Center,
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val baseSize = size.minDimension * 0.64f * pulse
                val corner = CornerRadius(baseSize * 0.34f, baseSize * 0.34f)
                val center = Offset(size.width / 2f, size.height / 2f)

                val haloBrush = Brush.linearGradient(
                    colors = listOf(cLeft.copy(alpha = 0.34f), cMid.copy(alpha = 0.28f), cRight.copy(alpha = 0.32f)),
                    start = Offset(0f, center.y),
                    end = Offset(size.width, center.y),
                )
                val angles = listOf(0f, 30f, 60f, 15f, 45f, 75f)
                angles.forEachIndexed { idx, baseAngle ->
                    val s = baseSize * (1.26f - idx * 0.06f)
                    rotate(degrees = baseAngle + rot * (if (idx % 2 == 0) 1f else -0.6f), pivot = center) {
                        drawRoundRect(
                            brush = haloBrush,
                            topLeft = Offset(center.x - s / 2f, center.y - s / 2f),
                            size = Size(s, s),
                            cornerRadius = corner,
                        )
                    }
                }

                // Bright luminous center core
                val coreRadius = size.minDimension * 0.295f * pulse
                drawCircle(
                    brush = Brush.linearGradient(
                        colors = listOf(cLeft.copy(alpha = 0.86f), cMid.copy(alpha = 0.90f), cRight.copy(alpha = 0.88f)),
                        start = Offset(center.x - coreRadius, center.y - coreRadius * 0.5f),
                        end = Offset(center.x + coreRadius, center.y + coreRadius * 0.5f),
                    ),
                    radius = coreRadius,
                    center = center,
                )
            }

            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    text = countText,
                    fontSize = 62.sp,
                    fontWeight = FontWeight.Bold,
                    color = Color.White,
                    letterSpacing = (-2).sp,
                )
                Text(
                    text = subtitle,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Normal,
                    color = Color.White.copy(alpha = 0.94f),
                )
            }
        }
    }

    @Composable
    private fun CommandPillInput(
        value: String,
        liveConnected: Boolean,
        onValueChange: (String) -> Unit,
        onSend: () -> Unit,
        onMicClick: () -> Unit,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .shadow(10.dp, RoundedCornerShape(30.dp), ambientColor = Color(0x16000000), spotColor = Color(0x16000000))
                .background(Color.White, RoundedCornerShape(30.dp))
                .padding(start = 20.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(modifier = Modifier.weight(1f)) {
                if (value.isEmpty()) {
                    Text("Ask or speak in Hinglish…", color = Color(0xFF9CA3AF), fontSize = 15.sp)
                }
                BasicTextField(
                    value = value,
                    onValueChange = onValueChange,
                    textStyle = TextStyle(color = Color(0xFF17181C), fontSize = 15.sp),
                    cursorBrush = SolidColor(Color(0xFF17181C)),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            if (value.isNotBlank()) {
                IconButton(
                    onClick = onSend,
                    modifier = Modifier.size(40.dp).background(Color(0xFF141518), CircleShape),
                ) {
                    Icon(Icons.Rounded.ArrowUpward, contentDescription = "Send", tint = Color.White)
                }
            } else {
                IconButton(
                    onClick = onMicClick,
                    modifier = Modifier
                        .size(40.dp)
                        .background(if (liveConnected) Color(0xFFEF4444) else Color.Transparent, CircleShape),
                ) {
                    Icon(
                        imageVector = if (liveConnected) Icons.Outlined.MicOff else Icons.Outlined.Mic,
                        contentDescription = "Live Voice",
                        tint = if (liveConnected) Color.White else Color(0xFF6B7280),
                    )
                }
            }
        }
    }

    @Composable
    private fun FloatingIconDock(
        activeTab: DockTab,
        onSelect: (DockTab) -> Unit,
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            listOf(
                DockTab.ORB to Icons.Rounded.Home,
                DockTab.DISCOVER to Icons.Outlined.Search,
                DockTab.SHIELD to Icons.Outlined.Security,
            ).forEach { (tab, icon) ->
                val selected = activeTab == tab
                Box(
                    modifier = Modifier
                        .size(58.dp)
                        .shadow(12.dp, RoundedCornerShape(18.dp), ambientColor = Color(0x1C000000), spotColor = Color(0x1C000000))
                        .background(Color.White, RoundedCornerShape(18.dp))
                        .clickable { onSelect(tab) },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = if (tab == DockTab.ORB && !selected) Icons.Outlined.Home else icon,
                        contentDescription = tab.name,
                        tint = if (selected) Color(0xFF141518) else Color(0xFF4B5563),
                        modifier = Modifier.size(26.dp),
                    )
                }
            }
        }
    }

    @OptIn(ExperimentalLayoutApi::class)
    @Composable
    private fun ShortcutsView(
        secondsSaved: Int,
        savedSkills: List<dev.aegisdive.memory.SavedSkill>,
        onChipRun: (String) -> Unit,
        onDeleteSkill: (String) -> Unit,
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("Quick Actions & Shortcuts", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            Text("Try zero-latency local commands (0 API quota, works offline):", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("Alarm lagao 7 am", "Timer 5 min", "Guide mode", "Ask mode", "Go home", "Stop / Ruko").forEach { chip ->
                    AssistChip(onClick = { onChipRun(chip) }, label = { Text(chip) })
                }
            }
            Card(shape = RoundedCornerShape(22.dp), colors = CardDefaults.cardColors(containerColor = Color.White), modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("Encrypted Shortcuts", fontWeight = FontWeight.SemiBold)
                        Text("${secondsSaved}s saved", color = Color(0xFF047857), fontSize = 13.sp, fontWeight = FontWeight.Medium)
                    }
                    if (savedSkills.isEmpty()) {
                        Text("Safe completed runs can be saved here (Keystore AES-256-GCM). Banking, OTP & tainted runs are never saved.", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    } else {
                        savedSkills.forEach { sk ->
                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                Text(sk.title, fontSize = 14.sp)
                                TextButton(onClick = { onDeleteSkill(sk.id) }) { Text("Delete") }
                            }
                        }
                    }
                }
            }
        }
    }

    @Composable
    private fun ShieldSettingsView(
        hasKey: Boolean,
        strictOffline: Boolean,
        floatingOrbOn: Boolean,
        totalShielded: Int,
        userBlockedCount: Int,
        apiKeyInput: String,
        blockPkgInput: String,
        checklistItems: List<HyperOsChecklist.ChecklistItem>,
        auditEntries: List<dev.aegisdive.safety.RedactedAuditLogger.AuditEntry>,
        onApiKeyChange: (String) -> Unit,
        onSaveKey: () -> Unit,
        onForgetKeys: () -> Unit,
        onToggleOffline: (Boolean) -> Unit,
        onToggleFloating: (Boolean) -> Unit,
        onBlockPkgChange: (String) -> Unit,
        onAddBlockedPkg: () -> Unit,
        onOpenChecklistItem: (HyperOsChecklist.ChecklistItem) -> Unit,
        onClearAudit: () -> Unit,
    ) {
        var keyFeedback by remember { mutableStateOf("") }
        var blockFeedback by remember { mutableStateOf("") }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("Shield & Setup", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)

            Card(shape = RoundedCornerShape(22.dp), colors = CardDefaults.cardColors(containerColor = Color.White), modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Floating Orb Overlay", fontWeight = FontWeight.Medium)
                            Text("Control from any app + HyperOS Quick Tile", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Switch(checked = floatingOrbOn, onCheckedChange = onToggleFloating)
                    }
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Strict Offline Mode", fontWeight = FontWeight.Medium)
                            Text("Blocks all outbound cloud traffic", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Switch(checked = strictOffline, onCheckedChange = onToggleOffline)
                    }
                }
            }

            Card(shape = RoundedCornerShape(22.dp), colors = CardDefaults.cardColors(containerColor = Color.White), modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("BYO Gemini API Key (Keystore)", fontWeight = FontWeight.SemiBold)
                    Text(
                        if (hasKey) "✓ Encrypted in Android Keystore (AES-256-GCM)" else "Works on Free Tier: Decision 2 (10K RPD), Live 1, Flash-Lite & Helium",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedTextField(
                        value = apiKeyInput,
                        onValueChange = { onApiKeyChange(it); keyFeedback = "" },
                        placeholder = { Text("Paste Gemini API key…") },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    if (keyFeedback.isNotEmpty()) {
                        Text(keyFeedback, fontSize = 12.sp, color = Color(0xFFB91C1C))
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = {
                            val trimmed = apiKeyInput.trim()
                            when {
                                trimmed.length < 10 -> keyFeedback = "Enter a valid API key (minimum 10 characters)."
                                trimmed.length > 512 || trimmed.any { it.isWhitespace() || it.code < 0x20 || it.code == 0x7F } ->
                                    keyFeedback = "API key contains invalid characters or is too long."
                                else -> {
                                    onSaveKey()
                                    keyFeedback = ""
                                }
                            }
                        }) { Text("Save") }
                        OutlinedButton(onClick = { onForgetKeys(); keyFeedback = "" }) { Text("Forget Keys") }
                    }
                }
            }

            Card(shape = RoundedCornerShape(22.dp), colors = CardDefaults.cardColors(containerColor = Color.White), modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("UPI & Banking Hard-Blocklist ($totalShielded apps)", fontWeight = FontWeight.SemiBold)
                    Text("${app.blocklist.allDefaultPackages().size} immutable defaults + $userBlockedCount custom", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    OutlinedTextField(
                        value = blockPkgInput,
                        onValueChange = { onBlockPkgChange(it); blockFeedback = "" },
                        placeholder = { Text("Add package (e.g. com.mybank.app)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    if (blockFeedback.isNotEmpty()) {
                        Text(blockFeedback, fontSize = 12.sp, color = Color(0xFFB91C1C))
                    }
                    Button(onClick = {
                        val candidate = blockPkgInput.trim().lowercase()
                        val alreadyBlocked = app.blocklist.isBlocked(candidate) != null
                        val beforeCount = userBlockedCount
                        onAddBlockedPkg()
                        if (app.blocklist.userPackages().size == beforeCount) {
                            blockFeedback = if (alreadyBlocked) {
                                "That package is already blocked."
                            } else {
                                "Use a valid package name like com.mybank.app."
                            }
                        }
                    }) { Text("Add Blocked App") }
                }
            }

            HyperOsChecklistCard(items = checklistItems, onOpenItem = onOpenChecklistItem)
            RedactedDiagnosticsCard(entries = auditEntries, onClear = onClearAudit)
        }
    }

    private suspend fun runCommand(rawInput: String, mode: AgentMode): String {
        when (val local = LocalIntentRouter.parse(rawInput)) {
            is LocalIntentRouter.LocalCommand.StopNow -> {
                stopEverything("Instant stop")
                return "Stopped immediately."
            }
            is LocalIntentRouter.LocalCommand.PauseNow -> {
                OverlayController.setState(OrbState.IDLE, "Paused")
                return "Paused."
            }
            is LocalIntentRouter.LocalCommand.ResumeNow -> {
                OverlayController.setState(OrbState.IDLE, "Ready")
                return "Ready."
            }
            is LocalIntentRouter.LocalCommand.SwitchMode -> {
                OverlayController.setMode(local.mode)
                return "Switched to ${local.mode.name} mode."
            }
            is LocalIntentRouter.LocalCommand.GoHome -> {
                val ok = AegisAccessibilityService.instance?.performGlobalNav(NavAction.HOME) == true
                return if (ok) "Went Home." else "Enable Accessibility first."
            }
            is LocalIntentRouter.LocalCommand.GoBack -> {
                val ok = AegisAccessibilityService.instance?.performGlobalNav(NavAction.BACK) == true
                return if (ok) "Went Back." else "Enable Accessibility first."
            }
            is LocalIntentRouter.LocalCommand.ShowRecents -> {
                val ok = AegisAccessibilityService.instance?.performGlobalNav(NavAction.RECENTS) == true
                return if (ok) "Opened Recents." else "Enable Accessibility first."
            }
            is LocalIntentRouter.LocalCommand.SetAlarm -> {
                val intent = Intent(AlarmClock.ACTION_SET_ALARM).apply {
                    putExtra(AlarmClock.EXTRA_HOUR, local.hour)
                    putExtra(AlarmClock.EXTRA_MINUTES, local.minute)
                    putExtra(AlarmClock.EXTRA_SKIP_UI, false)
                }
                return if (runCatching { startActivity(intent) }.isSuccess)
                    "Alarm ready for %02d:%02d".format(local.hour, local.minute)
                else "No Clock app found."
            }
            is LocalIntentRouter.LocalCommand.SetTimerSeconds -> {
                val intent = Intent(AlarmClock.ACTION_SET_TIMER).apply {
                    putExtra(AlarmClock.EXTRA_LENGTH, local.seconds)
                    putExtra(AlarmClock.EXTRA_SKIP_UI, false)
                }
                return if (runCatching { startActivity(intent) }.isSuccess)
                    "Timer opened (${local.seconds}s)"
                else "No Timer app found."
            }
            is LocalIntentRouter.LocalCommand.OpenAppByName -> {
                val targetName = local.appName.trim().lowercase()
                if (targetName.length < 2) return "Please specify an app name (at least 2 letters)."
                val launcherIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                val resolved = packageManager.queryIntentActivities(launcherIntent, 0)
                val exactMatch = resolved.firstOrNull { info ->
                    info.loadLabel(packageManager).toString().lowercase() == targetName
                }
                val matchPkg = (exactMatch ?: resolved.firstOrNull { info ->
                    info.loadLabel(packageManager).toString().lowercase().contains(targetName)
                })?.activityInfo?.packageName
                if (matchPkg == null) return "App '${local.appName}' not found."
                if (app.blocklist.isBlocked(matchPkg) != null) {
                    OverlayController.setState(OrbState.BLOCKED, "Blocked app")
                    return "Hard-blocked: banking/UPI/security apps cannot be launched by AegisDive."
                }
                val launch = packageManager.getLaunchIntentForPackage(matchPkg)
                    ?: return "Cannot open '${local.appName}'."
                return if (runCatching { startActivity(launch) }.isSuccess) "Opened ${local.appName}."
                else "Cannot open '${local.appName}'."
            }
            null -> Unit
        }

        if (app.strictOffline) return "Strict Offline ON — only local intents run."
        if (!app.secretVault.hasSecret(SecretVault.SLOT_GEMINI_API_KEY)) return "Add your Gemini API key in Shield."
        if (!app.privacyConsent.hasAcknowledged()) return "Accept the Free Tier privacy notice first."

        val svc = AegisAccessibilityService.instance ?: return "Enable AegisDive Controls in Accessibility."
        val snapshot = svc.captureSnapshot()
        val fw = app.firewall.evaluate(
            SafetyFirewall.ScreenContext(
                packageName = snapshot.packageName,
                isFlagSecure = snapshot.isFlagSecure,
                hasUnreadableWindow = snapshot.hasUnreadableWindow,
                visibleTexts = snapshot.nodes.map { it.effectiveLabel },
                actionType = SafetyFirewall.ActionType.READ_ONLY,
            ),
        )
        if (fw.verdict == SafetyFirewall.Verdict.HARD_BLOCK || fw.verdict == SafetyFirewall.Verdict.HAND_TO_USER) {
            OverlayController.setState(OrbState.BLOCKED, "Blocked")
            return fw.humanMessage
        }

        OverlayController.setState(OrbState.THINKING, "Checking Decision 2…")
        val reply = app.fastPlanner.planNextStep(
            userGoal = rawInput,
            mode = mode,
            snapshot = snapshot,
            historyDigest = emptyList(),
            networkPolicy = app.currentNetworkPolicy(),
        ).getOrElse {
            OverlayController.setState(OrbState.IDLE, "Ready")
            return "Planner error: unable to reach model."
        }
        val firstAction = reply.actions.firstOrNull() ?: return reply.spokenText
        val mapped = mapAction(firstAction) ?: return reply.spokenText

        val engine = buildEngine(svc)
        engine.startNewGoal()
        return when (val outcome = engine.executeStep(rawInput, mode, mapped)) {
            is StepOutcome.Verified -> reply.spokenText.ifBlank { outcome.message }
            is StepOutcome.Unconfirmed -> outcome.message
            is StepOutcome.Guided -> outcome.spokenInstruction
            is StepOutcome.AwaitingConfirm -> {
                pendingApprovedRun.set(PendingApprovedRun(outcome.tokenId, rawInput, mode, mapped))
                OverlayController.showConfirm(
                    ConfirmPrompt(outcome.tokenId, outcome.targetBounds, outcome.reason, outcome.riskLabel),
                )
                outcome.reason
            }
            is StepOutcome.HandedToUser -> outcome.message
            is StepOutcome.Blocked -> {
                OverlayController.setState(OrbState.BLOCKED, outcome.reasonCode)
                outcome.message
            }
            is StepOutcome.RefusedStaleOrLoop -> outcome.message
        }
    }

    internal fun encodeToolStatus(status: String, code: String? = null): String =
        kotlinx.serialization.json.buildJsonObject {
            put("status", kotlinx.serialization.json.JsonPrimitive(status))
            if (code != null) put("code", kotlinx.serialization.json.JsonPrimitive(code))
        }.toString()

    internal fun parseLiveToolAction(argsJson: String): PlannedActionDto? = runCatching {
        val obj = kotlinx.serialization.json.Json.parseToJsonElement(argsJson) as? kotlinx.serialization.json.JsonObject
            ?: return null
        val type = (obj["action_type"] as? kotlinx.serialization.json.JsonPrimitive)?.content ?: return null
        val nodeId = (obj["node_id"] as? kotlinx.serialization.json.JsonPrimitive)?.content?.toIntOrNull()
        val text = (obj["text"] as? kotlinx.serialization.json.JsonPrimitive)?.content
        val risk = (obj["risk"] as? kotlinx.serialization.json.JsonPrimitive)?.content ?: "none"
        val reason = (obj["reason"] as? kotlinx.serialization.json.JsonPrimitive)?.content.orEmpty()
        PlannedActionDto(type = type, nodeId = nodeId, text = text, risk = risk, reason = reason)
    }.getOrNull()

    private fun buildEngine(svc: AegisAccessibilityService) = PhoneEngine(
        bridge = object : PhoneEngine.DeviceBridge {
            override suspend fun snapshot(): UiSnapshot = svc.captureSnapshot()
            override suspend fun tapNode(node: UiNode, screenW: Int, screenH: Int) =
                svc.performTap(node.bounds.centerX.toFloat(), node.bounds.centerY.toFloat(), screenW, screenH)
            override suspend fun typeText(node: UiNode, text: String) = svc.performSetText(node.bounds, text)
            override suspend fun scroll(direction: ScrollDirection, screenW: Int, screenH: Int) =
                svc.performSwipe(direction, screenW, screenH)
            override suspend fun globalNav(nav: NavAction) = svc.performGlobalNav(nav)
            override suspend fun openIntent(intent: ScreenAction.OpenIntent) = false
            override suspend fun showGuideHighlight(node: UiNode, spokenInstruction: String) {
                OverlayController.showGuide(node.bounds, spokenInstruction)
            }
            override suspend fun speak(message: String) {
                OverlayController.setState(OrbState.IDLE, message.take(26))
            }
        },
        firewall = app.firewall,
        approvalGate = app.approvalGate,
        taintTracker = app.taintTracker,
        auditLogger = app.auditLogger,
        secondaryGate = app.decision2Client.asSecondaryGate({ app.currentNetworkPolicy() }),
    )

    internal fun mapAction(dto: PlannedActionDto): ScreenAction? {
        val risk = runCatching { SafetyFirewall.RiskClaim.valueOf(dto.risk.trim().uppercase()) }
            .getOrDefault(SafetyFirewall.RiskClaim.SECURITY)
        return when (dto.type.lowercase()) {
            "tap" -> dto.nodeId?.let { ScreenAction.TapNode(it, riskClaim = risk, reason = dto.reason) }
            "type" -> dto.nodeId?.let { ScreenAction.TypeText(it, dto.text.orEmpty(), riskClaim = risk, reason = dto.reason) }
            "scroll" -> ScreenAction.Scroll(
                runCatching { ScrollDirection.valueOf(dto.direction?.uppercase() ?: "DOWN") }
                    .getOrDefault(ScrollDirection.DOWN),
            )
            "nav" -> ScreenAction.GlobalNav(
                runCatching { NavAction.valueOf(dto.nav?.uppercase() ?: "BACK") }
                    .getOrDefault(NavAction.BACK),
            )
            "guide" -> dto.nodeId?.let { ScreenAction.GuideHighlight(it, dto.reason.ifBlank { "Tap here" }) }
            "speak" -> ScreenAction.SpeakOnly(dto.text.orEmpty().ifBlank { dto.reason })
            else -> null
        }
    }

    override fun onDestroy() {
        AegisAccessibilityService.onEmergencyPause = null
        OverlayController.onEmergencyStop = null
        OverlayController.onOrbTap = null
        OverlayController.onConfirmDecision = null
        pendingApprovedRun.set(null)
        audioStreamer.release()
        app.liveClient.disconnect()
        super.onDestroy()
    }
}
