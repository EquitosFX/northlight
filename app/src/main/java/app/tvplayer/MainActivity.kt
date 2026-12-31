package app.tvplayer

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.tvplayer.ui.AppRoot
import app.tvplayer.ui.theme.AppTheme
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        app.tvplayer.ui.components.Timing.activityCreatedAt = android.os.SystemClock.uptimeMillis()
        super.onCreate(savedInstanceState)
        val container = (application as NorthlightApp).container
        val settings = container.settings
        intent?.data?.let { container.openLink.value = it }
        container.opening()
        container.paintAhead(resources.displayMetrics)

        setContent {
            val themeId by settings.theme.collectAsStateWithLifecycle(initialValue = remember { settings.lastTheme })
            val scope = rememberCoroutineScope()

            AppTheme(themeId = themeId, animate = !container.lowPower) {
                AppRoot(
                    themeId = themeId,
                    onThemeChange = { chosen -> scope.launch { settings.setTheme(chosen) } },
                    container = container,
                )
            }

            // The start-up picture (its colour, the S, the name and the slogan) is the window's background: left there,
            // it was painted again underneath every frame Skyfall ever drew. Gone once the first screen covers it.
            androidx.compose.runtime.LaunchedEffect(Unit) {
                repeat(3) { androidx.compose.runtime.withFrameNanos { } }
                window.setBackgroundDrawable(NothingBehind)
            }
        }
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        intent.data?.let { (application as NorthlightApp).container.openLink.value = it }
    }
}

/** An empty window background. (See-through, as the start-up picture counts as: changing that would have Android make the window's surface again.) */
private object NothingBehind : android.graphics.drawable.Drawable() {
    override fun draw(canvas: android.graphics.Canvas) = Unit
    override fun setAlpha(alpha: Int) = Unit
    override fun setColorFilter(colorFilter: android.graphics.ColorFilter?) = Unit

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = android.graphics.PixelFormat.TRANSLUCENT
}
