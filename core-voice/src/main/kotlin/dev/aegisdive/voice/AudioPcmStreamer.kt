package dev.aegisdive.voice

import android.annotation.SuppressLint
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AutomaticGainControl
import android.media.audiofx.NoiseSuppressor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Full-duplex PCM audio streamer for Gemini Live 1:
 * - Captures 16 kHz 16-bit mono PCM with hardware AEC/NS/AGC (handles talking over YouTube!).
 * - Plays 24 kHz 16-bit mono PCM with instant [flushPlayback] on barge-in interruption.
 */
class AudioPcmStreamer(
    private val autoStopDetector: VoiceAutoStopDetector = VoiceAutoStopDetector(),
) {
    private var recorder: AudioRecord? = null
    private var audioTrack: AudioTrack? = null
    private var recordJob: Job? = null
    private var aec: AcousticEchoCanceler? = null
    private var ns: NoiseSuppressor? = null
    private var agc: AutomaticGainControl? = null

    @Volatile
    private var muted: Boolean = false

    @SuppressLint("MissingPermission")
    fun startCapture(
        scope: CoroutineScope,
        onChunk: (ByteArray) -> Unit,
        onAutoPause: () -> Unit,
    ) {
        stopCapture()
        autoStopDetector.reset()

        val minBuf = AudioRecord.getMinBufferSize(
            INPUT_SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        ).coerceAtLeast(CHUNK_BYTES_100MS * 2)

        val rec = AudioRecord(
            MediaRecorder.AudioSource.VOICE_COMMUNICATION, // Enables hardware echo cancellation
            INPUT_SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            minBuf,
        )
        if (rec.state != AudioRecord.STATE_INITIALIZED) {
            rec.release()
            return
        }

        val sessionId = rec.audioSessionId
        if (AcousticEchoCanceler.isAvailable()) {
            aec = AcousticEchoCanceler.create(sessionId)?.apply { enabled = true }
        }
        if (NoiseSuppressor.isAvailable()) {
            ns = NoiseSuppressor.create(sessionId)?.apply { enabled = true }
        }
        if (AutomaticGainControl.isAvailable()) {
            agc = AutomaticGainControl.create(sessionId)?.apply { enabled = true }
        }

        recorder = rec
        rec.startRecording()
        recordJob = scope.launch(Dispatchers.IO) {
            val buf = ByteArray(CHUNK_BYTES_100MS)
            while (isActive) {
                val read = rec.read(buf, 0, buf.size)
                if (read > 0 && !muted) {
                    val copy = buf.copyOf(read)
                    onChunk(copy)
                    val rms = VoiceAutoStopDetector.computePcm16Rms(copy)
                    if (autoStopDetector.onFrame(rms, 100L)) {
                        onAutoPause()
                    }
                }
            }
        }
    }

    fun setMuted(isMuted: Boolean) {
        muted = isMuted
    }

    fun stopCapture() {
        recordJob?.cancel()
        recordJob = null
        runCatching { recorder?.stop() }
        recorder?.release()
        recorder = null
        aec?.release(); aec = null
        ns?.release(); ns = null
        agc?.release(); agc = null
    }

    fun playChunk24k(pcmBytes: ByteArray) {
        if (pcmBytes.isEmpty()) return
        val track = ensureAudioTrack() ?: return
        track.write(pcmBytes, 0, pcmBytes.size, AudioTrack.WRITE_NON_BLOCKING)
    }

    /** Called immediately on `serverContent.interrupted` for crisp barge-in silence. */
    fun flushPlayback() {
        audioTrack?.let {
            runCatching {
                it.pause()
                it.flush()
                it.play()
            }
        }
    }

    fun release() {
        stopCapture()
        audioTrack?.let {
            runCatching { it.stop() }
            it.release()
        }
        audioTrack = null
    }

    private fun ensureAudioTrack(): AudioTrack? {
        audioTrack?.let { return it }
        val minBuf = AudioTrack.getMinBufferSize(
            OUTPUT_SAMPLE_RATE,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        ).coerceAtLeast(4800 * 2)

        val track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANT)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build(),
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(OUTPUT_SAMPLE_RATE)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build(),
            )
            .setBufferSizeInBytes(minBuf)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
        track.play()
        audioTrack = track
        return track
    }

    companion object {
        const val INPUT_SAMPLE_RATE = 16_000
        const val OUTPUT_SAMPLE_RATE = 24_000
        const val CHUNK_BYTES_100MS = 3_200 // 1600 samples * 2 bytes
    }
}
