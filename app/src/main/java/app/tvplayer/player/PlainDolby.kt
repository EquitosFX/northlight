package app.tvplayer.player

import android.content.Context
import android.hardware.display.DisplayManager
import android.media.MediaCodecInfo.CodecProfileLevel
import android.net.Uri
import android.view.Display
import androidx.annotation.OptIn
import androidx.media3.common.DataReader
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.mediacodec.MediaCodecUtil
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.text.SubtitleParser
import app.tvplayer.core.player.PictureRescue

/**
 * What this box can show, and which kinds of Dolby Vision to play as ordinary HDR on it.
 *
 * Profile 7 (4K films copied from disc) is the usual black screen: the player hands it to the box's
 * Dolby Vision decoder, which mostly can't show it, although the same file carries an ordinary HDR
 * picture every 4K box can. It's played as that unless both the box and the TV say they can show it.
 * Any other kind that turns out black is remembered and played that way from then on.
 */
@OptIn(UnstableApi::class)
class BoxPicture(private val context: Context) {
    private val saved = context.getSharedPreferences("box_picture", Context.MODE_PRIVATE)

    fun playsPlain(profile: Int?): Boolean =
        profile in PictureRescue.WITH_ORDINARY_PICTURE && (saved.getBoolean("plain$profile", false) || (profile == 7 && !showsSeven))

    /** This kind came out black: from now on, its ordinary picture. */
    fun usePlain(profile: Int) = saved.edit().putBoolean("plain$profile", true).apply()

    private val showsSeven: Boolean by lazy {
        val tv = runCatching {
            @Suppress("DEPRECATION")
            context.getSystemService(DisplayManager::class.java)?.getDisplay(Display.DEFAULT_DISPLAY)?.hdrCapabilities?.supportedHdrTypes
                ?.contains(Display.HdrCapabilities.HDR_TYPE_DOLBY_VISION)
        }.getOrNull() == true
        tv && runCatching {
            MediaCodecUtil.getDecoderInfos(MimeTypes.VIDEO_DOLBY_VISION, false, false)
                .any { decoder -> decoder.profileLevels.any { it.profile == CodecProfileLevel.DolbyVisionProfileDvheDtb } }
        }.getOrDefault(false)
    }

    /** Whether the box's own video chip can show 4K (if it won't say, it's given the benefit of the doubt). */
    val showsFourK: Boolean by lazy {
        runCatching {
            MediaCodecUtil.getDecoderInfos(MimeTypes.VIDEO_H265, false, false)
                .any { it.hardwareAccelerated && it.isVideoSizeAndRateSupportedV21(3840, 2160, 24.0) }
        }.getOrDefault(true)
    }
}

/** [base], with the kinds of Dolby Vision [plain] picks out handed on as the ordinary HDR picture inside them. */
@OptIn(UnstableApi::class)
class PlainDolby(private val base: ExtractorsFactory, private val plain: (Int?) -> Boolean) : ExtractorsFactory {
    override fun setSubtitleParserFactory(subtitleParserFactory: SubtitleParser.Factory): ExtractorsFactory {
        base.setSubtitleParserFactory(subtitleParserFactory)
        return this
    }

    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
    override fun experimentalSetTextTrackTranscodingEnabled(textTrackTranscodingEnabled: Boolean): ExtractorsFactory {
        base.experimentalSetTextTrackTranscodingEnabled(textTrackTranscodingEnabled)
        return this
    }

    override fun createExtractors(): Array<Extractor> = wrap(base.createExtractors())

    override fun createExtractors(uri: Uri, responseHeaders: MutableMap<String, MutableList<String>>): Array<Extractor> =
        wrap(base.createExtractors(uri, responseHeaders))

    private fun wrap(all: Array<Extractor>): Array<Extractor> = Array(all.size) { PlainDolbyExtractor(all[it], plain) }

    companion object {
        /** The same picture described as ordinary HEVC, if [plain] says to; the box's normal decoder then ignores the Dolby parts. */
        fun ordinary(format: Format, plain: (Int?) -> Boolean): Format {
            val profile = PictureRescue.dolbyProfile(format.sampleMimeType, format.codecs) ?: return format
            if (profile !in PictureRescue.WITH_ORDINARY_PICTURE || !plain(profile)) return format
            return format.buildUpon().setSampleMimeType(MimeTypes.VIDEO_H265).setCodecs(null).build()
        }
    }
}

@OptIn(UnstableApi::class)
private class PlainDolbyExtractor(private val inner: Extractor, private val plain: (Int?) -> Boolean) : Extractor {
    override fun sniff(input: ExtractorInput): Boolean = inner.sniff(input)
    override fun getSniffFailureDetails() = inner.sniffFailureDetails
    override fun read(input: ExtractorInput, seekPosition: PositionHolder): Int = inner.read(input, seekPosition)
    override fun seek(position: Long, timeUs: Long) = inner.seek(position, timeUs)
    override fun release() = inner.release()
    override fun getUnderlyingImplementation(): Extractor = inner.underlyingImplementation

    override fun init(output: ExtractorOutput) = inner.init(
        object : ExtractorOutput {
            override fun track(id: Int, type: Int): TrackOutput = output.track(id, type).let { track ->
                if (type == androidx.media3.common.C.TRACK_TYPE_VIDEO) PlainDolbyTrack(track, plain) else track
            }
            override fun endTracks() = output.endTracks()
            override fun seekMap(seekMap: SeekMap) = output.seekMap(seekMap)
        },
    )
}

@OptIn(UnstableApi::class)
private class PlainDolbyTrack(private val track: TrackOutput, private val plain: (Int?) -> Boolean) : TrackOutput {
    override fun format(format: Format) = track.format(PlainDolby.ordinary(format, plain))
    override fun sampleData(input: DataReader, length: Int, allowEndOfInput: Boolean, sampleDataPart: Int): Int =
        track.sampleData(input, length, allowEndOfInput, sampleDataPart)
    override fun sampleData(data: ParsableByteArray, length: Int, sampleDataPart: Int) = track.sampleData(data, length, sampleDataPart)
    override fun sampleMetadata(timeUs: Long, flags: Int, size: Int, offset: Int, cryptoData: TrackOutput.CryptoData?) =
        track.sampleMetadata(timeUs, flags, size, offset, cryptoData)
}
