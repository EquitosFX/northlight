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
        }
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        intent.data?.let { (application as NorthlightApp).container.openLink.value = it }
    }
}
