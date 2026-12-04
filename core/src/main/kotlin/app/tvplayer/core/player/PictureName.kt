package app.tvplayer.core.player

/**
 * A video format in plain words, for saying which kind of picture a box couldn't show:
 * "4K Dolby Vision profile 5", "4K HEVC HDR10", "HD AV1".
 */
object PictureName {
    fun of(mime: String?, codecs: String?, width: Int, height: Int, hdr10: Boolean): String {
        val size = when {
            height >= 2000 || width >= 3000 -> "4K "
            height >= 700 || width >= 1200 -> "HD "
            else -> ""
        }
        val kind = when (mime) {
            "video/dolby-vision" -> "Dolby Vision" + (DV_PROFILE.find(codecs.orEmpty())?.groupValues?.get(1)?.toIntOrNull()?.let { " profile $it" } ?: "")
            "video/hevc" -> "HEVC" + if (hdr10) " HDR10" else ""
            "video/av01" -> "AV1"
            "video/x-vnd.on2.vp9" -> "VP9"
            "video/avc" -> "H.264"
            "video/mpeg2" -> "MPEG-2"
            null -> "an unknown format"
            else -> mime.substringAfter('/')
        }
        return size + kind
    }

    private val DV_PROFILE = Regex("^dv[a-z0-9]{2}\\.(\\d{1,2})")
}
