package app.harvester.companion.media

import android.media.audiofx.Equalizer
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.tanh

// --- Section: SoftwarePcmGainAndSafetyLimiter ---

/**
 * Speaker-safe software PCM audio processor providing 100%-200% loudness boost,
 * optional mono downmix, and optional dialogue clarity boost with C1-continuous
 * soft-clipping limiting so audio never clips harshly or harms device speakers.
 */
@UnstableApi
internal class UhPcmGainLimiterProcessor : BaseAudioProcessor() {

    @Volatile
    private var boostPercent: Int = 100

    @Volatile
    private var monoDownmix: Boolean = false

    @Volatile
    private var dialogueBoost: Boolean = false

    private var channelCount: Int = 2
    private var encoding: Int = C.ENCODING_PCM_16BIT
    private var currentGain: Float = 1.0f
    private var hpAlpha: Float = 0.98f
    private var prevIn: FloatArray = FloatArray(2)
    private var prevOut: FloatArray = FloatArray(2)
    private var frameScratch: FloatArray = FloatArray(8)

    fun setBoostPercent(percent: Int) {
        boostPercent = percent.coerceIn(100, 200)
    }

    fun setMonoDownmix(enabled: Boolean) {
        monoDownmix = enabled
    }

    fun setDialogueBoost(enabled: Boolean) {
        dialogueBoost = enabled
    }

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT &&
            inputAudioFormat.encoding != C.ENCODING_PCM_FLOAT
        ) {
            return AudioProcessor.AudioFormat.NOT_SET
        }
        channelCount = inputAudioFormat.channelCount.coerceAtLeast(1)
        encoding = inputAudioFormat.encoding
        val sr = inputAudioFormat.sampleRate.coerceAtLeast(8000)
        hpAlpha = exp(-2.0 * PI * 140.0 / sr.toDouble()).toFloat().coerceIn(0.85f, 0.995f)
        if (prevIn.size < channelCount) {
            prevIn = FloatArray(channelCount)
            prevOut = FloatArray(channelCount)
        }
        if (frameScratch.size < channelCount) {
            frameScratch = FloatArray(channelCount)
        }
        return inputAudioFormat
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val remaining = inputBuffer.remaining()
        if (remaining == 0) return

        val pct = boostPercent
        val mono = monoDownmix && channelCount >= 2
        val voice = dialogueBoost
        val baseGain = 1.0f + ((pct - 100) / 100f) * 1.5f
        val targetGain = if (voice) baseGain * 1.22f else baseGain

        // Fast zero-overhead pass-through when all DSP stages are idle.
        if (pct <= 100 && !mono && !voice && abs(currentGain - 1.0f) < 0.001f) {
            currentGain = 1.0f
            val out = replaceOutputBuffer(remaining)
            out.put(inputBuffer)
            out.flip()
            return
        }

        val ch = channelCount
        val out = replaceOutputBuffer(remaining)
        if (encoding == C.ENCODING_PCM_16BIT) {
            val bytesPerFrame = ch * 2
            val frameCount = remaining / bytesPerFrame
            for (f in 0 until frameCount) {
                currentGain += (targetGain - currentGain) * 0.0025f
                if (mono) {
                    var sum = 0f
                    for (c in 0 until ch) {
                        sum += inputBuffer.getShort().toFloat() / 32768f
                    }
                    var sample = sum / ch.toFloat()
                    if (voice) {
                        val hp = hpAlpha * (prevOut[0] + sample - prevIn[0])
                        prevIn[0] = sample
                        prevOut[0] = hp
                        sample = hp
                    }
                    val limited = softLimit(sample * currentGain)
                    val s16 = (limited * 32767f).roundToInt().coerceIn(-32768, 32767).toShort()
                    for (c in 0 until ch) {
                        out.putShort(s16)
                    }
                } else {
                    for (c in 0 until ch) {
                        var sample = inputBuffer.getShort().toFloat() / 32768f
                        if (voice) {
                            val hp = hpAlpha * (prevOut[c] + sample - prevIn[c])
                            prevIn[c] = sample
                            prevOut[c] = hp
                            sample = hp
                        }
                        val limited = softLimit(sample * currentGain)
                        val s16 = (limited * 32767f).roundToInt().coerceIn(-32768, 32767).toShort()
                        out.putShort(s16)
                    }
                }
            }
            while (inputBuffer.hasRemaining()) {
                out.put(inputBuffer.get())
            }
        } else {
            val bytesPerFrame = ch * 4
            val frameCount = remaining / bytesPerFrame
            for (f in 0 until frameCount) {
                currentGain += (targetGain - currentGain) * 0.0025f
                if (mono) {
                    var sum = 0f
                    for (c in 0 until ch) {
                        sum += inputBuffer.getFloat()
                    }
                    var sample = sum / ch.toFloat()
                    if (voice) {
                        val hp = hpAlpha * (prevOut[0] + sample - prevIn[0])
                        prevIn[0] = sample
                        prevOut[0] = hp
                        sample = hp
                    }
                    val limited = softLimit(sample * currentGain)
                    for (c in 0 until ch) {
                        out.putFloat(limited)
                    }
                } else {
                    for (c in 0 until ch) {
                        var sample = inputBuffer.getFloat()
                        if (voice) {
                            val hp = hpAlpha * (prevOut[c] + sample - prevIn[c])
                            prevIn[c] = sample
                            prevOut[c] = hp
                            sample = hp
                        }
                        out.putFloat(softLimit(sample * currentGain))
                    }
                }
            }
            while (inputBuffer.hasRemaining()) {
                out.put(inputBuffer.get())
            }
        }
        out.flip()
    }

    override fun onFlush(streamMetadata: AudioProcessor.StreamMetadata) {
        prevIn.fill(0f)
        prevOut.fill(0f)
    }

    override fun onReset() {
        prevIn.fill(0f)
        prevOut.fill(0f)
        currentGain = 1.0f
    }

    private fun softLimit(x: Float): Float {
        val ax = abs(x)
        if (ax <= 0.75f) return x
        val excess = ax - 0.75f
        val limited = 0.75f + 0.22f * tanh((excess / 0.22f).toDouble()).toFloat()
        return if (x >= 0f) limited else -limited
    }
}

// --- Section: FiveBandHardwareEqualizer ---

internal enum class EqPreset(val label: String, val gainsNormalized: FloatArray) {
    FLAT("Flat", floatArrayOf(0f, 0f, 0f, 0f, 0f)),
    BASS_BOOST("Bass", floatArrayOf(0.75f, 0.45f, 0.05f, 0f, 0.10f)),
    VOICE("Voice", floatArrayOf(-0.25f, 0.15f, 0.65f, 0.55f, 0.10f)),
    CINEMA("Cinema", floatArrayOf(0.55f, 0.25f, 0.10f, 0.35f, 0.45f)),
    ROCK("Rock", floatArrayOf(0.50f, 0.20f, -0.15f, 0.30f, 0.60f)),
    CUSTOM("Custom", floatArrayOf(0f, 0f, 0f, 0f, 0f)),
}

internal data class EqBandUi(
    val index: Int,
    val label: String,
    val levelMb: Int,
    val minMb: Int,
    val maxMb: Int,
)

internal class UhEqualizerController {
    private var equalizer: Equalizer? = null
    private var attachedSessionId: Int = C.AUDIO_SESSION_ID_UNSET
    private var enabled: Boolean = false
    private var currentPreset: EqPreset = EqPreset.FLAT
    private var customBandsMb: IntArray = intArrayOf(0, 0, 0, 0, 0)
    private var minMb: Int = -1500
    private var maxMb: Int = 1500
    private var bandLabels: List<String> = listOf("60Hz", "230Hz", "910Hz", "3.6kHz", "14kHz")

    fun attach(audioSessionId: Int): List<EqBandUi> {
        if (audioSessionId == C.AUDIO_SESSION_ID_UNSET || audioSessionId == 0) return snapshotBands()
        if (attachedSessionId == audioSessionId && equalizer != null) {
            applyCurrentToHardware()
            return snapshotBands()
        }
        release()
        attachedSessionId = audioSessionId
        runCatching {
            val eq = Equalizer(0, audioSessionId)
            val range = eq.bandLevelRange
            minMb = range.getOrNull(0)?.toInt() ?: -1500
            maxMb = range.getOrNull(1)?.toInt() ?: 1500
            val count = eq.numberOfBands.toInt().coerceIn(1, 10)
            val labels = ArrayList<String>(count)
            for (i in 0 until count) {
                val hz = eq.getCenterFreq(i.toShort()) / 1000
                labels.add(if (hz >= 1000) String.format(java.util.Locale.US, "%.1fkHz", hz / 1000f) else "${hz}Hz")
            }
            bandLabels = labels
            if (customBandsMb.size != count) {
                customBandsMb = IntArray(count) { 0 }
            }
            equalizer = eq
            applyCurrentToHardware()
        }.onFailure {
            equalizer = null
        }
        return snapshotBands()
    }

    fun setEnabled(isEnabled: Boolean): List<EqBandUi> {
        enabled = isEnabled
        applyCurrentToHardware()
        return snapshotBands()
    }

    fun applyPreset(preset: EqPreset): List<EqBandUi> {
        currentPreset = preset
        if (preset != EqPreset.CUSTOM) {
            val count = customBandsMb.size.coerceAtLeast(1)
            val ref = preset.gainsNormalized
            for (i in 0 until count) {
                val srcIdx = ((i.toFloat() / (count - 1).coerceAtLeast(1)) * (ref.size - 1)).roundToInt()
                    .coerceIn(0, ref.lastIndex)
                val g = ref[srcIdx]
                customBandsMb[i] = if (g >= 0f) (g * maxMb).roundToInt() else (g * -minMb).roundToInt()
            }
            enabled = preset != EqPreset.FLAT
        }
        applyCurrentToHardware()
        return snapshotBands()
    }

    fun setBandLevel(bandIndex: Int, levelMb: Int): List<EqBandUi> {
        if (bandIndex !in customBandsMb.indices) return snapshotBands()
        currentPreset = EqPreset.CUSTOM
        enabled = true
        customBandsMb[bandIndex] = levelMb.coerceIn(minMb, maxMb)
        applyCurrentToHardware()
        return snapshotBands()
    }

    fun restoreState(isEnabled: Boolean, preset: EqPreset, bandsMb: List<Int>): List<EqBandUi> {
        enabled = isEnabled
        currentPreset = preset
        if (preset == EqPreset.CUSTOM) {
            for (i in customBandsMb.indices) {
                val saved = bandsMb.getOrNull(i) ?: 0
                customBandsMb[i] = saved.coerceIn(minMb, maxMb)
            }
        } else {
            val count = customBandsMb.size.coerceAtLeast(1)
            val ref = preset.gainsNormalized
            for (i in 0 until count) {
                val srcIdx = ((i.toFloat() / (count - 1).coerceAtLeast(1)) * (ref.size - 1)).roundToInt()
                    .coerceIn(0, ref.lastIndex)
                val g = ref[srcIdx]
                customBandsMb[i] = if (g >= 0f) (g * maxMb).roundToInt() else (g * -minMb).roundToInt()
            }
        }
        applyCurrentToHardware()
        return snapshotBands()
    }

    fun snapshotBands(): List<EqBandUi> {
        val count = min(bandLabels.size, customBandsMb.size)
        return (0 until count).map { i ->
            EqBandUi(
                index = i,
                label = bandLabels[i],
                levelMb = customBandsMb[i],
                minMb = minMb,
                maxMb = maxMb,
            )
        }
    }

    private fun applyCurrentToHardware() {
        val eq = equalizer ?: return
        runCatching {
            eq.enabled = enabled
            val count = min(eq.numberOfBands.toInt(), customBandsMb.size)
            for (i in 0 until count) {
                val target = if (enabled) customBandsMb[i].coerceIn(minMb, maxMb) else 0
                eq.setBandLevel(i.toShort(), target.toShort())
            }
        }
    }

    fun release() {
        runCatching { equalizer?.release() }
        equalizer = null
        attachedSessionId = C.AUDIO_SESSION_ID_UNSET
    }
}

// --- Section: PcmAudioDelayProcessor ---

@UnstableApi
internal class UhAudioDelayProcessor : BaseAudioProcessor() {

    @Volatile
    private var delayMs: Long = 0L

    private var bytesPerFrame: Int = 4
    private var sampleRateHz: Int = 48_000
    private var ringBuffer: ByteArray = ByteArray(0)
    private var ringCapacity: Int = 0
    private var ringReadPos: Int = 0
    private var ringWritePos: Int = 0
    private var ringBufferedBytes: Int = 0
    private var silenceBytesRemaining: Int = 0
    private var skipBytesRemaining: Int = 0
    private var configuredDelayMs: Long = 0L

    fun setDelayMs(ms: Long) {
        val clamped = ms.coerceIn(-2000L, 2000L)
        if (delayMs != clamped) {
            delayMs = clamped
        }
    }

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT) {
            return AudioProcessor.AudioFormat.NOT_SET
        }
        bytesPerFrame = (inputAudioFormat.channelCount * 2).coerceAtLeast(2)
        sampleRateHz = inputAudioFormat.sampleRate.coerceAtLeast(8000)
        // Allocate ring buffer capable of up to 2.1 seconds of PCM audio
        val maxDelayBytes = ((sampleRateHz * 21L) / 10L).toInt() * bytesPerFrame
        if (ringBuffer.size < maxDelayBytes) {
            ringBuffer = ByteArray(maxDelayBytes)
        }
        ringCapacity = maxDelayBytes
        resetDelayLine(delayMs)
        return inputAudioFormat
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val targetDelay = delayMs
        if (targetDelay != configuredDelayMs) {
            resetDelayLine(targetDelay)
        }
        val remaining = inputBuffer.remaining()
        if (remaining == 0) return

        // Zero delay pass-through
        if (configuredDelayMs == 0L) {
            val out = replaceOutputBuffer(remaining)
            out.put(inputBuffer)
            out.flip()
            return
        }

        // Negative delay: drop leading audio frames to advance audio relative to video
        if (configuredDelayMs < 0L) {
            if (skipBytesRemaining > 0) {
                val toSkip = min(remaining, skipBytesRemaining)
                inputBuffer.position(inputBuffer.position() + toSkip)
                skipBytesRemaining -= toSkip
            }
            val left = inputBuffer.remaining()
            if (left > 0) {
                val out = replaceOutputBuffer(left)
                out.put(inputBuffer)
                out.flip()
            }
            return
        }

        // Positive delay: emit leading silence, then stream through PCM ring buffer
        val out = replaceOutputBuffer(remaining)
        var bytesToProcess = remaining
        val tmp = ByteArray(min(remaining, 8192))
        while (bytesToProcess > 0) {
            val chunk = min(bytesToProcess, tmp.size)
            inputBuffer.get(tmp, 0, chunk)
            for (i in 0 until chunk) {
                if (ringCapacity > 0) {
                    ringBuffer[ringWritePos] = tmp[i]
                    ringWritePos = (ringWritePos + 1) % ringCapacity
                    if (ringBufferedBytes < ringCapacity) ringBufferedBytes++
                }
                if (silenceBytesRemaining > 0) {
                    out.put(0.toByte())
                    silenceBytesRemaining--
                } else if (ringBufferedBytes > 0 && ringCapacity > 0) {
                    out.put(ringBuffer[ringReadPos])
                    ringReadPos = (ringReadPos + 1) % ringCapacity
                    ringBufferedBytes--
                } else {
                    out.put(tmp[i])
                }
            }
            bytesToProcess -= chunk
        }
        out.flip()
    }

    override fun onFlush(streamMetadata: AudioProcessor.StreamMetadata) {
        resetDelayLine(delayMs)
    }

    override fun onReset() {
        ringBuffer = ByteArray(0)
        ringCapacity = 0
        ringReadPos = 0
        ringWritePos = 0
        ringBufferedBytes = 0
        silenceBytesRemaining = 0
        skipBytesRemaining = 0
        configuredDelayMs = 0L
    }

    private fun resetDelayLine(targetMs: Long) {
        configuredDelayMs = targetMs
        ringReadPos = 0
        ringWritePos = 0
        ringBufferedBytes = 0
        val frames = ((kotlin.math.abs(targetMs) * sampleRateHz) / 1000L).toInt()
        val byteCount = frames * bytesPerFrame
        if (targetMs > 0L) {
            silenceBytesRemaining = min(byteCount, ringCapacity)
            skipBytesRemaining = 0
        } else if (targetMs < 0L) {
            silenceBytesRemaining = 0
            skipBytesRemaining = byteCount
        } else {
            silenceBytesRemaining = 0
            skipBytesRemaining = 0
        }
    }
}
