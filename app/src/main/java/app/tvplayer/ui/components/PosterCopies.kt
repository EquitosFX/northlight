package app.tvplayer.ui.components

import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import coil.decode.DataSource
import coil.intercept.Interceptor
import coil.request.ErrorResult
import coil.request.ImageResult
import coil.request.SuccessResult
import coil.size.Dimension
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.io.File
import java.security.MessageDigest

/**
 * Keeps a small ready copy of each picture your provider hosts itself (most Series posters), at the
 * size it's shown, after the first time it's shown. The speed test found these pictures took the
 * Chromecast 50–90 ms each to unpack at full size, against a few for TMDB's right-sized ones, which
 * made scrolling Series posters stutter. Next time, the small copy is unpacked instead: it looks the
 * same at that size. If a copy can't be read, the original is used as before. Pictures with see-through
 * parts (channel logos) are left alone.
 */
object PosterCopies : Interceptor {
    @Volatile private var folder: File? = null
    // One at a time, so saving them never crowds out anything else.
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))

    /** Pictures shown and waiting for a quiet moment to be copied (each is held in memory until then). */
    private val waiting = java.util.concurrent.atomic.AtomicInteger()

    fun init(cacheDir: File) {
        folder = File(cacheDir, "poster-copies").apply { mkdirs() }
    }

    override suspend fun intercept(chain: Interceptor.Chain): ImageResult {
        val request = chain.request
        val url = request.data as? String
        val dir = folder
        if (dir == null || url == null || !url.startsWith("http") || url.contains("image.tmdb.org")) return chain.proceed(request)
        val width = (chain.size.width as? Dimension.Pixels)?.px ?: return chain.proceed(request)
        val height = (chain.size.height as? Dimension.Pixels)?.px ?: return chain.proceed(request)
        if (width < MIN_SIDE || height < MIN_SIDE) return chain.proceed(request)
        val copy = File(dir, name(url, width, height))
        if (copy.length() > 0) {
            PictureStats.fromCopies.incrementAndGet()
            val result = chain.proceed(request.newBuilder().data(copy).build())
            if (result !is ErrorResult) return result
            copy.delete()
        }
        val result = chain.proceed(request)
        if (result is SuccessResult && result.dataSource != DataSource.MEMORY_CACHE) {
            val bitmap = (result.drawable as? BitmapDrawable)?.bitmap
            // Copying a picture off the graphics chip makes it wait, so it's only done once nothing is moving.
            // (It used to be skipped if anything was: pictures load just after a press, so hardly any were
            // ever copied, and the full-size ones were unpacked again every time.)
            if (bitmap != null && !bitmap.hasAlpha() && waiting.incrementAndGet() <= MAX_WAITING) {
                scope.launch {
                    try {
                        Quiet.await()
                        save(bitmap, copy, dir)
                    } finally {
                        waiting.decrementAndGet()
                    }
                }
            } else if (bitmap != null && !bitmap.hasAlpha()) {
                waiting.decrementAndGet()
            }
        }
        return result
    }

    private fun save(bitmap: Bitmap, copy: File, dir: File) {
        runCatching {
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND)
            // Pictures on the graphics chip are copied out first so they can be saved.
            val plain = if (android.os.Build.VERSION.SDK_INT >= 26 && bitmap.config == Bitmap.Config.HARDWARE) {
                bitmap.copy(Bitmap.Config.ARGB_8888, false) ?: return
            } else {
                bitmap
            }
            val part = File(dir, copy.name + ".part")
            part.outputStream().use { plain.compress(Bitmap.CompressFormat.JPEG, QUALITY, it) }
            if (plain !== bitmap) plain.recycle()
            part.renameTo(copy)
            // Kept to a sensible number: the oldest copies go first.
            if (copy.name.hashCode() % 50 == 0) prune(dir)
        }
    }

    private fun prune(dir: File) {
        val files = dir.listFiles()?.takeIf { it.size > MAX_COPIES } ?: return
        files.sortedBy { it.lastModified() }.take(files.size - MAX_COPIES).forEach { it.delete() }
    }

    private fun name(url: String, width: Int, height: Int): String {
        val digest = MessageDigest.getInstance("SHA-1").digest("$url@${width}x$height".toByteArray())
        return digest.joinToString("") { "%02x".format(it) } + ".jpg"
    }

    private const val QUALITY = 92
    private const val MAX_WAITING = 40
    private const val MIN_SIDE = 120
    private const val MAX_COPIES = 4_000
}
