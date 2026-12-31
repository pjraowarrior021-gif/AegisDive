package dev.aegisdive.overlay

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.app.NotificationCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/**
 * Floating draggable Skydive orb + guide ring + target-anchored confirmation pill.
 *
 * Security & ergonomics invariants:
 * - Checks `Settings.canDrawOverlays` before adding windows.
 * - Exposes instant **STOP** button firing on `ACTION_DOWN` (never delayed by long-press).
 * - Excludes itself cleanly when [setTemporarilyHiddenForCapture] is called before screenshots.
 * - Non-exported foreground service with persistent STOP notification action.
 */
class FloatingOrbService : LifecycleService() {

    private var windowManager: WindowManager? = null
    private var orbContainer: LinearLayout? = null
    private var orbBadge: TextView? = null
    private var guideView: GuideOverlayView? = null
    private var confirmCard: LinearLayout? = null
    private var orbParams: WindowManager.LayoutParams? = null

    override fun onCreate() {
        super.onCreate()
        instance = this
        startForeground(NOTIF_ID, buildNotification("AegisDive ready"))

        if (!Settings.canDrawOverlays(this)) {
            OverlayController.setState(OrbState.OFF, "Overlay permission required.")
            stopSelf()
            return
        }

        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        attachGuideOverlay()
        attachOrb()
        observeState()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        if (intent?.action == ACTION_STOP) {
            OverlayController.onEmergencyStop?.invoke()
            OverlayController.reset()
            stopSelf()
        }
        return START_NOT_STICKY
    }

    fun setTemporarilyHiddenForCapture(hidden: Boolean) {
        val v = if (hidden) View.INVISIBLE else View.VISIBLE
        orbContainer?.visibility = v
        confirmCard?.visibility = if (hidden) View.GONE else confirmCard?.visibility ?: View.GONE
    }

    private fun observeState() {
        lifecycleScope.launch {
            OverlayController.uiState.collectLatest { model ->
                updateOrbAppearance(model)
                guideView?.setGuide(model.guidePrompt)
                updateConfirmCard(model.confirmPrompt)
            }
        }
    }

    private fun attachGuideOverlay() {
        val view = GuideOverlayView(this)
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        )
        runCatching { windowManager?.addView(view, params) }
        guideView = view
    }

    private fun attachOrb() {
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(24, 16, 24, 16)
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 64f
                setColor(Color.parseColor("#EE1C1917"))
                setStroke(4, Color.parseColor("#FF10B981"))
            }
        }

        val badge = TextView(this).apply {
            text = "● Ready"
            setTextColor(Color.WHITE)
            textSize = 13f
            setPadding(8, 0, 16, 0)
        }

        val stopBtn = TextView(this).apply {
            text = "STOP"
            setTextColor(Color.WHITE)
            textSize = 11f
            setPadding(18, 8, 18, 8)
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 32f
                setColor(Color.parseColor("#FFDC2626"))
            }
            // Instant stop on touch down (Freedive / icode-dive safety pattern)
            setOnTouchListener { _, event ->
                if (event.action == MotionEvent.ACTION_DOWN) {
                    OverlayController.onEmergencyStop?.invoke()
                    true
                } else false
            }
        }

        container.addView(badge)
        container.addView(stopBtn)

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.END
            x = 24
            y = 260
        }

        var startX = 0
        var startY = 0
        var touchX = 0f
        var touchY = 0f
        var moved = false

        badge.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    startX = params.x
                    startY = params.y
                    touchX = event.rawX
                    touchY = event.rawY
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (touchX - event.rawX).toInt()
                    val dy = (event.rawY - touchY).toInt()
                    if (kotlin.math.abs(dx) > 10 || kotlin.math.abs(dy) > 10) moved = true
                    params.x = (startX + dx).coerceAtLeast(8)
                    params.y = (startY + dy).coerceAtLeast(80)
                    runCatching { windowManager?.updateViewLayout(container, params) }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) {
                        OverlayController.onOrbTap?.invoke()
                    }
                    true
                }
                else -> false
            }
        }

        orbBadge = badge
        orbContainer = container
        orbParams = params
        runCatching { windowManager?.addView(container, params) }
    }

    private fun updateOrbAppearance(model: OrbUiModel) {
        val ringColor = when (model.orbState) {
            OrbState.OFF -> "#FF78716C"
            OrbState.IDLE -> "#FF10B981"
            OrbState.LISTENING -> "#FF3B82F6"
            OrbState.THINKING -> "#FF8B5CF6"
            OrbState.ACTING -> "#FF0EA5E9"
            OrbState.GUIDE -> "#FFF59E0B"
            OrbState.CONFIRM -> "#FFEA580C"
            OrbState.BLOCKED -> "#FFDC2626"
        }
        (orbContainer?.background as? GradientDrawable)?.setStroke(4, Color.parseColor(ringColor))
        val shortSubtitle = model.subtitle.take(26).let { if (it.isBlank()) model.orbState.label else it }
        orbBadge?.text = if (model.muted) "🔇 Muted" else "● $shortSubtitle"
    }

    private var confirmJob: kotlinx.coroutines.Job? = null

    private fun updateConfirmCard(prompt: ConfirmPrompt?) {
        val wm = windowManager ?: return
        confirmJob?.cancel()
        confirmJob = null
        if (prompt == null) {
            confirmCard?.let { runCatching { wm.removeView(it) } }
            confirmCard = null
            return
        }
        confirmCard?.let { runCatching { wm.removeView(it) } }

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(36, 28, 36, 28)
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 36f
                setColor(Color.parseColor("#FA1C1917"))
                setStroke(4, Color.parseColor("#FFEA580C"))
            }
        }
        val titleView = TextView(this).apply {
            text = "Approval required (${prompt.remainingSeconds}s)"
            setTextColor(Color.parseColor("#FFFDBA74"))
            textSize = 13f
        }
        card.addView(titleView)
        card.addView(TextView(this).apply {
            text = prompt.reason
            setTextColor(Color.WHITE)
            textSize = 15f
            setPadding(0, 8, 0, 20)
        })
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        row.addView(Button(this).apply {
            text = "Cancel"
            setOnClickListener {
                confirmJob?.cancel()
                OverlayController.onConfirmDecision?.invoke(prompt.tokenId, false)
            }
        })
        row.addView(Button(this).apply {
            text = "Approve once"
            setOnClickListener {
                confirmJob?.cancel()
                OverlayController.onConfirmDecision?.invoke(prompt.tokenId, true)
            }
        })
        card.addView(row)

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.BOTTOM
            y = 140
        }
        confirmCard = card
        runCatching { wm.addView(card, params) }

        // Timeout = DENY fail-closed countdown
        confirmJob = lifecycleScope.launch {
            var remaining = prompt.remainingSeconds.coerceAtLeast(1)
            while (remaining > 0) {
                kotlinx.coroutines.delay(1000L)
                remaining--
                titleView.text = "Approval required (${remaining}s)"
            }
            OverlayController.onConfirmDecision?.invoke(prompt.tokenId, false)
            OverlayController.clearConfirm()
        }
    }

    private fun buildNotification(text: String): Notification {
        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(CHANNEL_ID, "AegisDive Overlay", NotificationManager.IMPORTANCE_LOW)
            nm.createNotificationChannel(ch)
        }
        val stopIntent = Intent(this, FloatingOrbService::class.java).apply { action = ACTION_STOP }
        val stopPending = PendingIntent.getService(
            this,
            101,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("AegisDive Active")
            .setContentText(text)
            .setOngoing(true)
            .addAction(android.R.drawable.ic_delete, "STOP", stopPending)
            .build()
    }

    override fun onDestroy() {
        confirmJob?.cancel()
        confirmJob = null
        val wm = windowManager
        orbContainer?.let { runCatching { wm?.removeView(it) } }
        guideView?.let { runCatching { wm?.removeView(it) } }
        confirmCard?.let { runCatching { wm?.removeView(it) } }
        instance = null
        super.onDestroy()
    }

    companion object {
        const val ACTION_STOP = "dev.aegisdive.overlay.STOP"
        private const val CHANNEL_ID = "aegisdive_overlay"
        private const val NOTIF_ID = 4201

        @Volatile
        var instance: FloatingOrbService? = null
            private set
    }
}
