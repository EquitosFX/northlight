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
        if ((delay.decodeSurround || delay.decodeForBoost) && format.sampleMimeType != androidx.media3.common.MimeTypes.AUDIO_RAW) {
            AudioSink.SINK_FORMAT_UNSUPPORTED
        } else {
            super.getFormatSupport(format)
        }

    override fun supportsFormat(format: androidx.media3.common.Format): Boolean = getFormatSupport(format) != AudioSink.SINK_FORMAT_UNSUPPORTED

    override fun getCurrentPositionUs(sourceEnded: Boolean): Long {
        val position = super.getCurrentPositionUs(sourceEnded)
        if (position == AudioSink.CURRENT_POSITION_NOT_SET) return position
        return (position + delay.micros).coerceAtLeast(0)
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
