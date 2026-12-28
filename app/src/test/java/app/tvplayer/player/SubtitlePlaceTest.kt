package app.tvplayer.player

import androidx.annotation.OptIn
import androidx.media3.common.text.Cue
import androidx.media3.common.util.UnstableApi
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which subtitles go at the top of the picture. */
@OptIn(UnstableApi::class)
class SubtitlePlaceTest {
    @Test fun goesWhereItWasMeantFor() {
        assertTrue(isAtTop(0.1f, Cue.LINE_TYPE_FRACTION))
        assertFalse(isAtTop(0.9f, Cue.LINE_TYPE_FRACTION))
        // By row: from the top, or (below nought) from the bottom.
        assertTrue(isAtTop(1f, Cue.LINE_TYPE_NUMBER))
        assertFalse(isAtTop(-3f, Cue.LINE_TYPE_NUMBER))
        // Not placed at all: at the bottom, as usual.
        assertFalse(isAtTop(Cue.DIMEN_UNSET, Cue.TYPE_UNSET))
        assertFalse(isAtTop(Cue.DIMEN_UNSET, Cue.LINE_TYPE_NUMBER))
    }
}
