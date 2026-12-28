package app.tvplayer.player

import androidx.annotation.OptIn
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Films that played with sound over a black screen. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@OptIn(UnstableApi::class)
class NoPictureTest {
    private val context: android.content.Context = ApplicationProvider.getApplicationContext()

    private fun film(codecs: String) = Format.Builder().setSampleMimeType(MimeTypes.VIDEO_DOLBY_VISION).setCodecs(codecs)
        .setWidth(3840).setHeight(2160).setInitializationData(listOf(byteArrayOf(1, 2, 3))).build()

    @Test fun discDolbyVisionPlaysAsOrdinaryHdr() {
        val box = BoxPicture(context)
        // (This pretend box has no Dolby Vision.)
        val shown = PlainDolby.ordinary(film("dvhe.07.06"), box::playsPlain)
        assertEquals(MimeTypes.VIDEO_H265, shown.sampleMimeType)
        assertNull(shown.codecs)
        assertEquals(3840, shown.width)
        assertEquals(1, shown.initializationData.size)
    }

    @Test fun otherKindsAreLeftUntilTheyTurnOutBlack() {
        val box = BoxPicture(context)
        val eight = film("hev1.08.06")
        assertSame(eight, PlainDolby.ordinary(eight, box::playsPlain))
        box.usePlain(8)
        assertEquals(MimeTypes.VIDEO_H265, PlainDolby.ordinary(eight, BoxPicture(context)::playsPlain).sampleMimeType)
        // Profile 5 has no ordinary picture: never changed.
        val five = film("dvhe.05.06")
        assertSame(five, PlainDolby.ordinary(five) { true })
        // Nor is anything that isn't Dolby Vision.
        val plain = Format.Builder().setSampleMimeType(MimeTypes.VIDEO_H264).setCodecs("avc1.640028").build()
        assertSame(plain, PlainDolby.ordinary(plain) { true })
    }

    /** One damaged film doesn't switch Dolby Vision off for the rest; two put right by it do. */
    @Test fun oneBadFilmDoesNotTurnDolbyVisionOff() {
        val box = BoxPicture(context)
        fun opened(film: String) = BoxPicture(context).also { it.film = film }
        box.film = "http://example.test/1.mkv"
        box.usePlain(8)
        box.plainShowed(8)
        box.plainShowed(8)
        assertTrue(opened("http://example.test/1.mkv").playsPlain(8))
        assertFalse(opened("http://example.test/2.mkv").playsPlain(8))
        box.film = "http://example.test/2.mkv"
        box.usePlain(8)
        box.plainShowed(8)
        assertTrue(opened("http://example.test/3.mkv").playsPlain(8))
        assertFalse(opened("http://example.test/3.mkv").playsPlain(4))
        // What an older version kept for the whole box, after one film, no longer counts.
        context.getSharedPreferences("box_picture", android.content.Context.MODE_PRIVATE).edit().clear().putBoolean("plain8", true).commit()
        assertFalse(opened("http://example.test/4.mkv").playsPlain(8))
    }

    @Test fun aBoxThatListsNoDecodersIsGivenTheBenefitOfTheDoubt() = assertTrue(BoxPicture(context).showsFourK)

    @Test fun aDecoderThatMayOnlyHaveBeenBusyIsntRemembered() {
        val box = BoxPicture(context)
        box.film = "http://example.test/movie/a/b/busy.mkv"
        box.usePlain(8, keep = false)
        assertTrue(box.playsPlain(8))
        // Only that film, and not the next time Skyfall opens.
        box.film = "http://example.test/movie/a/b/other.mkv"
        assertFalse(box.playsPlain(8))
        assertFalse(BoxPicture(context).also { it.film = "http://example.test/movie/a/b/busy.mkv" }.playsPlain(8))
    }

    @Test fun filmsTheBackupPlayerShowedAreRemembered() {
        val url = "http://example.test/movie/a/b/1.mkv"
        val first = BackupFirst(context)
        assertFalse(first.has(url))
        first.remember(url)
        assertTrue(BackupFirst(context).has(url))
        assertFalse(first.has("http://example.test/movie/a/b/2.mkv"))
        // The address (it has the sign-in in it) isn't what's kept.
        val kept = context.getSharedPreferences("backup_first", android.content.Context.MODE_PRIVATE).all.keys
        assertTrue(kept.none { "example" in it || "movie" in it })
        first.forget(url)
        assertFalse(BackupFirst(context).has(url))
    }
}
