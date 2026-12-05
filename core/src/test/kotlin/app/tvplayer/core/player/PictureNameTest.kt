package app.tvplayer.core.player

import org.junit.Assert.assertEquals
import org.junit.Test

class PictureNameTest {
    @Test
    fun namesPictureFormatsPlainly() {
        assertEquals("4K Dolby Vision profile 5", PictureName.of("video/dolby-vision", "dvhe.05.06", 3840, 2160, hdr10 = false))
        assertEquals("4K Dolby Vision profile 8", PictureName.of("video/dolby-vision", "dvh1.08.06", 3840, 1600, hdr10 = true))
        assertEquals("4K HEVC HDR10", PictureName.of("video/hevc", "hvc1.2.4.L153", 3840, 2160, hdr10 = true))
        assertEquals("HD AV1", PictureName.of("video/av01", null, 1920, 1080, hdr10 = false))
        assertEquals("H.264", PictureName.of("video/avc", null, 720, 576, hdr10 = false))
        assertEquals("HD H.264 10-bit", PictureName.of("video/avc", "avc1.6E0028", 1920, 1080, hdr10 = false))
        assertEquals("an unknown format", PictureName.of(null, null, 0, 0, hdr10 = false))
    }

    @Test
    fun spotsSoftwareDecoders() {
        assertEquals(true, PictureName.isSoftware("c2.android.avc.decoder"))
        assertEquals(true, PictureName.isSoftware("OMX.google.h264.decoder"))
        assertEquals(false, PictureName.isSoftware("OMX.Nvidia.h264.decode"))
        assertEquals(false, PictureName.isSoftware("c2.amlogic.avc.decoder"))
    }

    @Test
    fun explainsAPictureThisBoxCantShow() {
        val shown = Problems.explain(Trouble.NO_PICTURE, film = true, picture = "4K Dolby Vision profile 5")
        assertEquals("The sound played, but this box can't show the picture", shown.headline)
        assertEquals(
            "It's in 4K Dolby Vision profile 5, which this box can't decode. Choose another copy if there is one, " +
                "or Settings › Player › Backup player can try it with a second player.",
            shown.detail,
        )
    }
}
