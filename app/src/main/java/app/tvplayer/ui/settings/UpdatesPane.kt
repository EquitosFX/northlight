package app.tvplayer.ui.settings

import app.tvplayer.ui.components.ButtonStyle
import app.tvplayer.ui.components.AppButton
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.tvplayer.data.UpdateRepository
import app.tvplayer.data.UpdateState
import app.tvplayer.ui.components.FocusSurface
import app.tvplayer.ui.components.Label
import app.tvplayer.ui.theme.AppTheme
import app.tvplayer.ui.theme.AppType
import java.util.Locale

/** Settings › Updates and diagnostics: check GitHub for a newer build and install it over this copy. */
@Composable
fun UpdatesPane(updates: UpdateRepository) {
    val colors = AppTheme.colors
    val context = LocalContext.current
    val state by updates.state.collectAsStateWithLifecycle()

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 6.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Label(text = "Updates", style = AppType.titleLarge)
        Label(text = "You have build ${updates.currentBuild}.", style = AppType.body, color = colors.textDim)

        when (val s = state) {
            UpdateState.Idle -> Label(
                text = "Skyfall checks GitHub once a day and puts a dot on Settings when there's a new build.",
                style = AppType.body,
                color = colors.textDim,
                maxLines = 2,
            )
            UpdateState.Checking -> Label(text = "Checking GitHub…", style = AppType.body, color = colors.accent)
            is UpdateState.UpToDate -> Label(
                text = if (s.build > updates.currentBuild) "Build ${s.build} is installed. Open Skyfall again to use it." else "You're up to date.",
                style = AppType.body,
                color = colors.accent,
            )
            is UpdateState.Available -> Label(
                text = "Build ${s.update.build} is ready" + sizeText(s.update.sizeBytes) + ".",
                style = AppType.title,
                color = colors.accent,
            )
            is UpdateState.Downloading -> {
                Label(text = "Downloading build ${s.update.build}… ${(s.fraction * 100).toInt()}%", style = AppType.body, color = colors.accent)
                ProgressBar(s.fraction)
            }
            is UpdateState.Installing -> Label(
                text = "Installing build ${s.update.build}. Confirm on the screen that appears; Skyfall closes when it's done, so open it again.",
                style = AppType.body,
                color = colors.accent,
                maxLines = 2,
            )
            is UpdateState.NeedsPermission -> Label(
                text = "First, allow Skyfall to install apps: Settings › Device Preferences › Security & restrictions › " +
                    "Unknown sources › Skyfall. Then come back and choose Try again.",
                style = AppType.body,
                color = colors.accent,
                maxLines = 3,
            )
            is UpdateState.Failed -> Label(text = s.message, style = AppType.body, color = colors.accent, maxLines = 3)
        }

        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.padding(top = 4.dp)) {
            when (state) {
                is UpdateState.Available -> {
                    AppButton("Download and install", style = ButtonStyle.PRIMARY) {
                        updates.downloadAndInstall()
                    }
                    AppButton("Check again") { updates.check() }
                }
                is UpdateState.NeedsPermission -> {
                    val screen = updates.permissionScreen()
                    if (screen != null) {
                        AppButton("Open that setting", style = ButtonStyle.PRIMARY) {
                            runCatching { context.startActivity(screen) }
                        }
                    }
                    AppButton("Try again", style = if (screen == null) ButtonStyle.PRIMARY else ButtonStyle.SECONDARY) { updates.downloadAndInstall() }
                }
                is UpdateState.Failed -> {
                    if ((state as UpdateState.Failed).update != null) {
                        AppButton("Try again", style = ButtonStyle.PRIMARY) {
                            updates.downloadAndInstall()
                        }
                    }
                    AppButton("Check for updates", style = if ((state as UpdateState.Failed).update == null) ButtonStyle.PRIMARY else ButtonStyle.SECONDARY) { updates.check() }
                }
                UpdateState.Idle, is UpdateState.UpToDate -> AppButton("Check for updates", style = ButtonStyle.PRIMARY) { updates.check() }
                else -> Unit
            }
        }

        // A private repository: updates need a read-only access token, entered here and kept on this box.
        var tokenText by remember { mutableStateOf(updates.token) }
        var tokenNote by remember { mutableStateOf<String?>(null) }
        var savedToken by remember { mutableStateOf(updates.token) }
        Label(text = "Private repository", style = AppType.titleLarge, modifier = Modifier.padding(top = 14.dp))
        Label(
            text = "While the GitHub repository is private, Skyfall needs a GitHub access token that can read it. " +
                "On github.com: Settings › Developer settings › Fine-grained tokens › Generate, pick only the northlight " +
                "repository, and give it Contents: Read-only. It's kept on this box only.",
            style = AppType.body,
            color = colors.textDim,
            maxLines = 4,
        )
        Label(
            text = if (savedToken.isEmpty()) "No token saved." else "A token is saved.",
            style = AppType.body,
            color = colors.accent,
        )
        app.tvplayer.ui.components.TvTextField(
            value = tokenText,
            onValueChange = { tokenText = it },
            label = "GitHub access token",
            placeholder = "Press OK to type or paste",
            isPassword = true,
            modifier = Modifier.width(430.dp),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            AppButton("Save and check") {
                updates.token = tokenText
                savedToken = updates.token
                tokenNote = "Saved. Checking GitHub with it…"
                updates.check()
            }
            if (savedToken.isNotEmpty()) {
                AppButton("Remove token") {
                    updates.token = ""
                    savedToken = ""
                    tokenText = ""
                    tokenNote = "Token removed."
                }
            }
        }
        tokenNote?.let { Label(text = it, style = AppType.body, color = colors.accent, maxLines = 2) }

        Label(
            text = "Updates come from the same GitHub release as the Downloader link and install over this copy, " +
                "keeping your playlists and settings.",
            style = AppType.caption,
            color = colors.textFaint,
            maxLines = 2,
            modifier = Modifier.padding(top = 10.dp),
        )
    }
}

private fun sizeText(bytes: Long): String =
    if (bytes <= 0) "" else String.format(Locale.UK, " (%.1f MB)", bytes / 1_048_576.0)

@Composable
private fun ProgressBar(fraction: Float) {
    val colors = AppTheme.colors
    Box(
        modifier = Modifier
            .width(360.dp)
            .height(6.dp)
            .clip(RoundedCornerShape(3.dp))
            .background(colors.glass),
    ) {
        Box(
            modifier = Modifier
                .fillMaxHeight()
                .fillMaxWidth(fraction.coerceIn(0f, 1f))
                .background(colors.accent),
        )
    }
}

