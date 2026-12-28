package app.tvplayer.ui.vod

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.mediacodec.MediaCodecUtil
import app.tvplayer.player.BoxPicture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The tallest picture this box can show, for putting a film's copies in order: 1080 on a box whose video chip
 * can't show 4K, otherwise no limit. Asking the box is slow, so it's asked once, away from the screen's thread.
 */
internal object TallestPicture {
    /** The answer, once it's known (no limit until then). */
    @Volatile var known: Int = Int.MAX_VALUE
        private set
    @Volatile private var asked = false

    suspend fun find(context: Context): Int {
        if (!asked) withContext(Dispatchers.IO) {
            if (listsDecoders() && !BoxPicture(context.applicationContext).showsFourK) known = 1080
            asked = true
        }
        return known
    }

    /** A box that lists no decoders at all for 4K's usual format is one that won't say, rather than one that can't. */
    @OptIn(UnstableApi::class)
    private fun listsDecoders(): Boolean =
        runCatching { MediaCodecUtil.getDecoderInfos(MimeTypes.VIDEO_H265, false, false).isNotEmpty() }.getOrDefault(false)
}
