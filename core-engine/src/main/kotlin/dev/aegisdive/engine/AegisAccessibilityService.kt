package dev.aegisdive.engine

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.resume

/**
 * Hardened Android AccessibilityService bridge for AegisDive.
 *
 * Security invariants:
 * - Protected by `android.permission.BIND_ACCESSIBILITY_SERVICE` in manifest (non-exported to apps).
 * - Never listens to `TYPE_VIEW_TEXT_CHANGED` (avoids capturing user's own typing/passwords).
 * - Reads `supplementalDescription` safely on API 36+ (fixes Chrome 159 unlabeled controls).
 * - Auto-pauses and clears active state on screen lock (`ACTION_SCREEN_OFF`).
 * - Idle watchdog auto-disables active session after [IDLE_TIMEOUT_MS] (5 minutes).
 */
class AegisAccessibilityService : AccessibilityService() {

    private val generationCounter = AtomicLong(0L)
    @Volatile
    private var lastActivityMs: Long = System.currentTimeMillis()
    @Volatile
    private var activeSessionAllowed: Boolean = false

    private val screenLockReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == Intent.ACTION_SCREEN_OFF || intent?.action == Intent.ACTION_USER_PRESENT) {
                if (intent.action == Intent.ACTION_SCREEN_OFF) {
                    activeSessionAllowed = false
                    _state.value = ServiceState.Paused("Screen locked — automation paused.")
                    onEmergencyPause?.invoke("SCREEN_LOCKED")
                }
            }
        }
    }

    sealed class ServiceState {
        data object Disconnected : ServiceState()
        data object Ready : ServiceState()
        data class Paused(val reason: String) : ServiceState()
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        lastActivityMs = System.currentTimeMillis()
        _state.value = ServiceState.Ready
        val filter = IntentFilter(Intent.ACTION_SCREEN_OFF)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(screenLockReceiver, filter, RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("DEPRECATION")
            registerReceiver(screenLockReceiver, filter)
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        event ?: return
        when (event.eventType) {
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED,
            AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED,
            AccessibilityEvent.TYPE_WINDOWS_CHANGED,
            AccessibilityEvent.TYPE_VIEW_SCROLLED -> {
                generationCounter.incrementAndGet()
            }
        }
    }

    override fun onInterrupt() {
        activeSessionAllowed = false
        _state.value = ServiceState.Paused("Accessibility interrupted.")
    }

    override fun onUnbind(intent: Intent?): Boolean {
        activeSessionAllowed = false
        runCatching { unregisterReceiver(screenLockReceiver) }
        instance = null
        _state.value = ServiceState.Disconnected
        return super.onUnbind(intent)
    }

    fun markActive() {
        lastActivityMs = System.currentTimeMillis()
        activeSessionAllowed = true
        _state.value = ServiceState.Ready
    }

    fun checkIdleTimeout(): Boolean {
        if (activeSessionAllowed && System.currentTimeMillis() - lastActivityMs > IDLE_TIMEOUT_MS) {
            activeSessionAllowed = false
            _state.value = ServiceState.Paused("Auto-paused after 5 quiet minutes.")
            return true
        }
        return false
    }

    fun captureSnapshot(): UiSnapshot {
        val dm = resources.displayMetrics
        val w = dm.widthPixels
        val h = dm.heightPixels
        val activeWindow = windows?.firstOrNull { it.isActive && it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
        val root = activeWindow?.root ?: rootInActiveWindow

        if (root == null) {
            return UiSnapshot(
                generationId = generationCounter.incrementAndGet(),
                packageName = "",
                screenWidth = w,
                screenHeight = h,
                hasUnreadableWindow = true,
                nodes = emptyList(),
            )
        }

        val pkg = root.packageName?.toString().orEmpty()
        val nodes = mutableListOf<UiNode>()
        var nextIndex = 0

        fun traverse(node: AccessibilityNodeInfo?, depth: Int) {
            if (node == null || depth > 24 || nodes.size >= 250) return
            if (!node.isVisibleToUser) return

            val rect = Rect()
            node.getBoundsInScreen(rect)
            val bounds = NodeBounds(rect.left, rect.top, rect.right, rect.bottom)

            val supplemental = readSupplementalDescription(node)
            val pwd = node.isPassword
            val rawText = if (pwd) "" else node.text?.toString().orEmpty()
            val desc = if (pwd) "" else node.contentDescription?.toString().orEmpty()
            val hint = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !pwd) {
                node.hintText?.toString().orEmpty()
            } else ""

            val stableKey = "${node.className}|${node.viewIdResourceName}|${rect.left},${rect.top}|$depth"
            if (bounds.isValid && (rawText.isNotBlank() || desc.isNotBlank() || supplemental.isNotBlank() ||
                    hint.isNotBlank() || node.isClickable || node.isEditable || node.isScrollable || node.isCheckable || pwd)
            ) {
                nodes += UiNode(
                    index = nextIndex++,
                    nodeKey = stableKey,
                    className = node.className?.toString().orEmpty(),
                    text = rawText,
                    contentDescription = desc,
                    supplementalDescription = supplemental,
                    viewId = node.viewIdResourceName.orEmpty(),
                    hintText = hint,
                    bounds = bounds,
                    clickable = node.isClickable,
                    editable = node.isEditable,
                    scrollable = node.isScrollable,
                    checkable = node.isCheckable,
                    checked = node.isChecked,
                    focused = node.isFocused,
                    password = pwd,
                    inputTypeHint = node.inputType.toString(),
                )
            }

            for (i in 0 until node.childCount) {
                traverse(node.getChild(i), depth + 1)
            }
        }

        traverse(root, 0)
        return UiSnapshot(
            generationId = generationCounter.incrementAndGet(),
            packageName = pkg,
            screenWidth = w,
            screenHeight = h,
            isFlagSecure = flagSecureDetector?.invoke(pkg) ?: false,
            hasUnreadableWindow = nodes.isEmpty(),
            nodes = nodes,
        )
    }

    /** Safely reads Android 16 (API 36) `supplementalDescription` when available without crashing on older APIs. */
    private fun readSupplementalDescription(node: AccessibilityNodeInfo): String {
        if (node.isPassword) return ""
        return runCatching {
            val method = node.javaClass.getMethod("getSupplementalDescription")
            (method.invoke(node) as? CharSequence)?.toString().orEmpty().take(500)
        }.getOrDefault("")
    }

    suspend fun performTap(x: Float, y: Float, screenW: Int, screenH: Int): Boolean {
        val safe = EdgeGuard.clampTap(x, y, screenW, screenH)
        val path = Path().apply { moveTo(safe.x, safe.y) }
        val stroke = GestureDescription.StrokeDescription(path, 0, 75)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        return dispatchGestureAwait(gesture)
    }

    suspend fun performSwipe(direction: ScrollDirection, screenW: Int, screenH: Int): Boolean {
        val (start, end) = EdgeGuard.safeSwipe(direction, screenW, screenH)
        val path = Path().apply {
            moveTo(start.x, start.y)
            lineTo(end.x, end.y)
        }
        val stroke = GestureDescription.StrokeDescription(path, 0, 280)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        return dispatchGestureAwait(gesture)
    }

    fun performSetText(targetBounds: NodeBounds, text: String): Boolean {
        if (text.length > MAX_SET_TEXT_LEN) return false
        val root = rootInActiveWindow ?: return false
        val target = findNodeAtBounds(root, targetBounds) ?: return false
        if (target.isPassword) return false // Hard refuse typing into password fields
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        return target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
    }

    fun performGlobalNav(nav: NavAction): Boolean = when (nav) {
        NavAction.HOME -> performGlobalAction(GLOBAL_ACTION_HOME)
        NavAction.BACK -> performGlobalAction(GLOBAL_ACTION_BACK)
        NavAction.RECENTS -> performGlobalAction(GLOBAL_ACTION_RECENTS)
        NavAction.DISMISS_KEYBOARD -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            performGlobalAction(GLOBAL_ACTION_DISMISS_NOTIFICATION_SHADE)
        } else {
            performGlobalAction(GLOBAL_ACTION_BACK)
        }
    }

    private fun findNodeAtBounds(node: AccessibilityNodeInfo?, target: NodeBounds, depth: Int = 0): AccessibilityNodeInfo? {
        if (node == null || depth > 24) return null
        val r = Rect()
        node.getBoundsInScreen(r)
        if (r.left == target.left && r.top == target.top && r.right == target.right && r.bottom == target.bottom && node.isEditable) {
            return node
        }
        for (i in 0 until node.childCount) {
            findNodeAtBounds(node.getChild(i), target, depth + 1)?.let { return it }
        }
        return null
    }

    private suspend fun dispatchGestureAwait(gesture: GestureDescription): Boolean =
        suspendCancellableCoroutine { cont ->
            val ok = dispatchGesture(
                gesture,
                object : GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription?) {
                        if (cont.isActive) cont.resume(true)
                    }

                    override fun onCancelled(gestureDescription: GestureDescription?) {
                        if (cont.isActive) cont.resume(false)
                    }
                },
                null,
            )
            if (!ok && cont.isActive) cont.resume(false)
        }

    companion object {
        const val IDLE_TIMEOUT_MS = 5 * 60_000L
        const val MAX_SET_TEXT_LEN = 5_000

        @Volatile
        var instance: AegisAccessibilityService? = null
            private set

        @Volatile
        var onEmergencyPause: ((String) -> Unit)? = null

        @Volatile
        var flagSecureDetector: ((String) -> Boolean)? = null

        private val _state = MutableStateFlow<ServiceState>(ServiceState.Disconnected)
        val state: StateFlow<ServiceState> = _state.asStateFlow()
    }
}
