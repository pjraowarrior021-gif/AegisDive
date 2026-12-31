package dev.aegisdive.engine

/**
 * Keeps injected touch/swipe coordinates safely inside the screen and outside
 * Android 16 / HyperOS 3 edge-navigation strips (Back swipe edges + Home pill).
 * Also avoids triggering Chrome pull-to-refresh when scrolling up at top of page.
 */
object EdgeGuard {
    private const val SIDE_INSET_PX = 48
    private const val TOP_INSET_PX = 140
    private const val BOTTOM_INSET_PX = 120

    data class SafePoint(val x: Float, val y: Float)

    fun clampTap(x: Float, y: Float, screenW: Int, screenH: Int): SafePoint {
        val safeW = screenW.coerceAtLeast(200)
        val safeH = screenH.coerceAtLeast(300)
        val cx = x.coerceIn(12f, (safeW - 12).toFloat())
        val cy = y.coerceIn(12f, (safeH - 12).toFloat())
        return SafePoint(cx, cy)
    }

    /**
     * Generates safe (start, end) swipe coordinates avoiding back-gesture edges and
     * pull-to-refresh top zones.
     */
    fun safeSwipe(
        direction: ScrollDirection,
        screenW: Int,
        screenH: Int,
    ): Pair<SafePoint, SafePoint> {
        val w = screenW.coerceAtLeast(200).toFloat()
        val h = screenH.coerceAtLeast(400).toFloat()
        val minX = SIDE_INSET_PX.coerceAtMost((w * 0.15f).toInt()).toFloat()
        val maxX = (w - minX)
        val minY = TOP_INSET_PX.coerceAtMost((h * 0.25f).toInt()).toFloat()
        val maxY = (h - BOTTOM_INSET_PX.coerceAtMost((h * 0.20f).toInt()))
        val midX = w / 2f
        val midY = (minY + maxY) / 2f

        return when (direction) {
            ScrollDirection.DOWN -> SafePoint(midX, maxY - 40f) to SafePoint(midX, minY + 40f)
            // Start slightly below top edge so browsers don't mistake scroll-up for pull-to-refresh
            ScrollDirection.UP -> SafePoint(midX, minY + 120f) to SafePoint(midX, maxY - 40f)
            ScrollDirection.RIGHT -> SafePoint(maxX - 40f, midY) to SafePoint(minX + 40f, midY)
            ScrollDirection.LEFT -> SafePoint(minX + 40f, midY) to SafePoint(maxX - 40f, midY)
        }
    }
}
