package app.tvplayer.ui.components

import kotlin.coroutines.cancellation.CancellationException

/**
 * [runCatching] for work a screen waits for: whatever goes wrong is caught, except being told to stop.
 * (Caught too, an answer nobody was waiting for any more came back as "nothing", over the newer one.)
 */
suspend inline fun <T> attempt(block: () -> T): Result<T> = try {
    Result.success(block())
} catch (e: CancellationException) {
    throw e
} catch (e: Throwable) {
    Result.failure(e)
}
