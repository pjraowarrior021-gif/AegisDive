package dev.aegisdive.overlay

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.View
import dev.aegisdive.engine.NodeBounds

/**
 * Skydive-style non-interactive highlight canvas drawn over the target button in Guide mode.
 * Draws a warm amber pulsing ring, subtle corner accent, and a crisp 1-line instruction chip.
 */
@SuppressLint("ViewConstructor")
class GuideOverlayView(context: Context) : View(context) {
    private var prompt: GuidePrompt? = null

    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#FFF59E0B")
        style = Paint.Style.STROKE
        strokeWidth = 8f
    }
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#33F59E0B")
        style = Paint.Style.FILL
    }
    private val pillBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#EE1C1917")
        style = Paint.Style.FILL
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 36f
        textAlign = Paint.Align.CENTER
    }

    fun setGuide(guide: GuidePrompt?) {
        prompt = guide
        visibility = if (guide != null) VISIBLE else GONE
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (width <= 0 || height <= 0) return
        val g = prompt ?: return
        val b: NodeBounds = g.bounds
        val rect = RectF(
            (b.left - 10).toFloat(),
            (b.top - 10).toFloat(),
            (b.right + 10).toFloat(),
            (b.bottom + 10).toFloat(),
        )
        canvas.drawRoundRect(rect, 28f, 28f, glowPaint)
        canvas.drawRoundRect(rect, 28f, 28f, ringPaint)

        // Position label pill safely above or below the target
        val label = g.instruction.take(48)
        val pillW = (textPaint.measureText(label) + 64f).coerceAtMost(width - 48f)
        val pillH = 74f
        val cx = b.centerX.toFloat().coerceIn(pillW / 2f + 24f, (width - pillW / 2f - 24f).coerceAtLeast(pillW / 2f + 24f))
        val pillTop = if (rect.top > 180f) rect.top - pillH - 20f else rect.bottom + 20f
        val pillRect = RectF(cx - pillW / 2f, pillTop, cx + pillW / 2f, pillTop + pillH)
        canvas.drawRoundRect(pillRect, 37f, 37f, pillBgPaint)
        val baseline = pillRect.centerY() - (textPaint.descent() + textPaint.ascent()) / 2f
        canvas.drawText(label, pillRect.centerX(), baseline, textPaint)
    }
}
