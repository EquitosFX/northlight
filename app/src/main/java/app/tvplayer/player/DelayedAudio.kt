package app.tvplayer.player

import android.content.Context
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink

/** The audio delay the viewer has set, shared with the playback thread. */
class AudioDelay {
    /** Positive: the sound comes later; negative: earlier. */
    @Volatile var micros: Long = 0

    /** Subtitles moved against the picture. Positive: later; negative: earlier. */
    @Volatile var subtitleMicros: Long = 0

    /**
     * Surround sound decoded by this box (Settings › Player) rather than passed to the TV or
     * soundbar as it is. Passed through, some soundbars pop and crackle while paused.
     */
    @Volatile var decodeSurround: Boolean = false

    /** Decoded by this box for what's playing because it has a volume boost (a soundbar's own decoding can't be boosted). */
    @Volatile var decodeForBoost: Boolean = false

    /** Decoded by this box for what's playing because it's sped up or slowed down (sound passed on undecoded only plays at normal speed). */
    @Volatile var decodeForSpeed: Boolean = false

    /** The delay in the sound's position as last reported: [micros], once the picture has been told of it. Playback thread. */
    internal var told: Long = 0
}

/**
 * Reports the sound's position shifted by [delay]. The picture keeps time by the sound, so this
 * moves the picture against it: lip sync for slow TVs and soundbars. Works whichever decoder plays
 * the sound (the TV box's own, or the built-in one for Dolby Digital and the like).
 */
@UnstableApi
private class DelayedAudioSink(sink: AudioSink, private val delay: AudioDelay) : ForwardingAudioSink(sink) {
    // With "this box decodes it" chosen, the TV or soundbar is never sent sound to decode itself, so
    // the player decodes it first. Applies from the next thing played.
    override fun getFormatSupport(format: androidx.media3.common.Format): Int =
        if ((delay.decodeSurround || delay.decodeForBoost || delay.decodeForSpeed) && format.sampleMimeType != androidx.media3.common.MimeTypes.AUDIO_RAW) {
            AudioSink.SINK_FORMAT_UNSUPPORTED
        } else {
            super.getFormatSupport(format)
        }

    override fun supportsFormat(format: androidx.media3.common.Format): Boolean = getFormatSupport(format) != AudioSink.SINK_FORMAT_UNSUPPORTED

    override fun getCurrentPositionUs(sourceEnded: Boolean): Long {
        val position = super.getCurrentPositionUs(sourceEnded)
        if (position == AudioSink.CURRENT_POSITION_NOT_SET) return position
        val by = delay.micros
        delay.told = by
        return (position + by).coerceAtLeast(0)
    }

    // (Something new, or another place in it: the position starts afresh, so nothing moves.)
    override fun flush() {
        delay.told = delay.micros
        super.flush()
    }
}

/**
 * Tells when the picture has to find its place afresh after the sound was moved. Moved later, the
 * picture's clock jumps on at once. Moved earlier, the clock can't go back, so it stands still until the
 * sound has caught up, and a picture placed meanwhile would be early.
 */
internal class SoundMoves {
    private var seen = 0L
    private var standingUs = 0L
    private var lastUs = 0L

    /** Starting something new or from another place, with the sound moved by [told] already. */
    fun settle(told: Long) {
        seen = told
        standingUs = 0L
    }

    /** Whether to place the next picture afresh, looked at about every 10 ms. The clock only moves while [playing]. */
    fun moved(told: Long, nowUs: Long, playing: Boolean, speed: Float): Boolean {
        val standing = standingUs > 0
        if (standing && playing) standingUs -= nowUs - lastUs
        lastUs = nowUs
        if (told == seen) return standing
        if (told < seen) standingUs = standingUs.coerceAtLeast(0) + ((seen - told) / speed).toLong()
        seen = told
        return true
    }
}

/**
 * The picture, moved the moment lip sync is changed. Pictures are shown to a steady rhythm, which the
 * player keeps to until they're more than 20 ms out: two presses of 10 ms did nothing, then the third
 * moved the picture 30 ms at once. When the sound moves, the rhythm is started again from the right place.
 */
@UnstableApi
private class PromptPicture(renderer: androidx.media3.exoplayer.Renderer, private val delay: AudioDelay) :
    androidx.media3.exoplayer.ForwardingRenderer(renderer) {
    private val moves = SoundMoves()
    private var speed = 1f
    private var wantedSpeed = 1f

    override fun setPlaybackSpeed(currentPlaybackSpeed: Float, targetPlaybackSpeed: Float) {
        speed = currentPlaybackSpeed
        wantedSpeed = targetPlaybackSpeed
        super.setPlaybackSpeed(currentPlaybackSpeed, targetPlaybackSpeed)
    }

    override fun enable(
        configuration: androidx.media3.exoplayer.RendererConfiguration,
        formats: Array<androidx.media3.common.Format>,
        stream: androidx.media3.exoplayer.source.SampleStream,
        positionUs: Long,
        joining: Boolean,
        mayRenderStartOfStream: Boolean,
        startPositionUs: Long,
        offsetUs: Long,
        mediaPeriodId: androidx.media3.exoplayer.source.MediaSource.MediaPeriodId,
    ) {
        moves.settle(delay.told)
        super.enable(configuration, formats, stream, positionUs, joining, mayRenderStartOfStream, startPositionUs, offsetUs, mediaPeriodId)
    }

    override fun resetPosition(positionUs: Long) {
        moves.settle(delay.told)
        super.resetPosition(positionUs)
    }

    override fun render(positionUs: Long, elapsedRealtimeUs: Long) {
        if (moves.moved(delay.told, elapsedRealtimeUs, state == androidx.media3.exoplayer.Renderer.STATE_STARTED, speed)) {
            // Only a change of speed makes the player forget the rhythm, so it's changed by the least there is
            // and back. (The decoder goes by the wanted speed, which stays as it is, so it isn't touched.)
            super.setPlaybackSpeed(Math.nextUp(speed), wantedSpeed)
            super.setPlaybackSpeed(speed, wantedSpeed)
        }
        super.render(positionUs, elapsedRealtimeUs)
    }
}

/** Gives the subtitles a clock shifted by [delay], so they come earlier or later than the picture. */
@UnstableApi
private class ShiftedSubtitles(renderer: androidx.media3.exoplayer.Renderer, private val delay: AudioDelay) :
    androidx.media3.exoplayer.ForwardingRenderer(renderer) {
    override fun render(positionUs: Long, elapsedRealtimeUs: Long) = super.render(positionUs - delay.subtitleMicros, elapsedRealtimeUs)
    override fun resetPosition(positionUs: Long) = super.resetPosition(positionUs - delay.subtitleMicros)
}

/**
 * The player's decoders: the TV box's own first, then the built-in FFmpeg decoder for sound it
 * can't handle (common on Google TV for Dolby Digital and MPEG layer 2 sound), plus lip sync.
 */
@UnstableApi
class DelayedAudioRenderersFactory(context: Context, private val delay: AudioDelay) : DefaultRenderersFactory(context) {
    init {
        setExtensionRendererMode(EXTENSION_RENDERER_MODE_ON)
    }

    override fun buildVideoRenderers(
        context: Context,
        extensionRendererMode: Int,
        mediaCodecSelector: androidx.media3.exoplayer.mediacodec.MediaCodecSelector,
        enableDecoderFallback: Boolean,
        eventHandler: android.os.Handler,
        eventListener: androidx.media3.exoplayer.video.VideoRendererEventListener,
        allowedVideoJoiningTimeMs: Long,
        out: ArrayList<androidx.media3.exoplayer.Renderer>,
    ) {
        val made = ArrayList<androidx.media3.exoplayer.Renderer>()
        super.buildVideoRenderers(context, extensionRendererMode, mediaCodecSelector, enableDecoderFallback, eventHandler, eventListener, allowedVideoJoiningTimeMs, made)
        made.forEach { out += PromptPicture(it, delay) }
    }

    override fun buildTextRenderers(
        context: Context,
        output: androidx.media3.exoplayer.text.TextOutput,
        outputLooper: android.os.Looper,
        extensionRendererMode: Int,
        out: ArrayList<androidx.media3.exoplayer.Renderer>,
    ) {
        val made = ArrayList<androidx.media3.exoplayer.Renderer>()
        super.buildTextRenderers(context, output, outputLooper, extensionRendererMode, made)
        made.forEach { out += ShiftedSubtitles(it, delay) }
    }

    override fun buildAudioSink(context: Context, enableFloatOutput: Boolean, enableAudioTrackPlaybackParams: Boolean): AudioSink? =
        super.buildAudioSink(context, enableFloatOutput, enableAudioTrackPlaybackParams)?.let { DelayedAudioSink(it, delay) }
}
