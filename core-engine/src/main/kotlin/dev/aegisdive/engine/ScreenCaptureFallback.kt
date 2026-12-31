package dev.aegisdive.engine

import android.graphics.Bitmap
import dev.aegisdive.safety.SafetyFirewall
import java.io.ByteArrayOutputStream

/**
 * Policy-gated screenshot fallback compressor.
 *
 * OFF by default! Captures/encodes only when BOTH:
 * 1) [SafetyFirewall.Evaluation.allowsScreenshot] == true (never on UPI/bank/FLAG_SECURE/OTP screens)
 * 2) [decisionNeedsVision] == true (UI tree is sparse — icons, canvas, maps, games)
 *
 * Compresses JPEG under 48 KiB so it fits cleanly inside WebRTC SCTP limits and saves Indian mobile data.
 */
object ScreenCaptureFallback {
    const val MAX_JPEG_BYTES = 48 * 1024
    const val TARGET_MAX_DIM = 720

    data class CapturePolicyInput(
        val firewallEvaluation: SafetyFirewall.Evaluation,
        val decisionNeedsVision: Boolean,
        val userOptedOutScreenshots: Boolean = false,
        val isFlagSecure: Boolean = false,
    )

    fun isScreenshotPermitted(input: CapturePolicyInput): Boolean {
        if (input.userOptedOutScreenshots) return false
        if (input.isFlagSecure) return false
        if (!input.firewallEvaluation.allowsScreenshot) return false
        return input.decisionNeedsVision
    }

    fun compressUnderLimit(source: Bitmap, maxBytes: Int = MAX_JPEG_BYTES): ByteArray {
        val scale = minOf(
            1f,
            TARGET_MAX_DIM.toFloat() / maxOf(source.width, source.height).coerceAtLeast(1),
        )
        val scaled = if (scale < 1f) {
            Bitmap.createScaledBitmap(
                source,
                (source.width * scale).toInt().coerceAtLeast(1),
                (source.height * scale).toInt().coerceAtLeast(1),
                true,
            )
        } else {
            source
        }

        val out = ByteArrayOutputStream()
        var quality = 72
        while (quality >= 28) {
            out.reset()
            scaled.compress(Bitmap.CompressFormat.JPEG, quality, out)
            if (out.size() <= maxBytes) break
            quality -= 10
        }
        if (scaled !== source) scaled.recycle()
        return out.toByteArray()
    }
}
