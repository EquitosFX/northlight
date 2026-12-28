package app.tvplayer.ui

import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.tvplayer.core.mylist.Reminder
import app.tvplayer.ui.components.Label
import app.tvplayer.ui.components.clockTime
import app.tvplayer.ui.theme.AppTheme
import app.tvplayer.ui.theme.AppType

// The pop-ups Skyfall shows over any screen, all in the one pop-up design (AppDialog).

/** "Skyfall closed unexpectedly": the error from last time, large enough to photograph and send. */
@Composable
internal fun CrashReport(text: String, onDismiss: () -> Unit) {
    val colors = AppTheme.colors
    app.tvplayer.ui.components.AppDialog(
        // (A job in the background stopping isn't the app closing, and the note says so.)
        title = if (text.startsWith(app.tvplayer.CrashLog.KEPT_GOING)) "Something went wrong in the background" else "Skyfall closed unexpectedly last time",
        width = 720.dp,
        onDismiss = onDismiss,
        buttons = listOf(app.tvplayer.ui.components.DialogButton("OK", primary = true, onClick = onDismiss)),
    ) {
        Label(text = "A photo of this screen helps get it fixed.", style = AppType.body, color = colors.textDim)
        Label(text = text, style = AppType.caption, color = colors.text, maxLines = 14)
    }
}

/** "Build N is ready": offered when Skyfall opens and finds a newer build. */
@Composable
internal fun UpdatePopup(build: Int, onUpdate: () -> Unit, onLater: () -> Unit) {
    app.tvplayer.ui.components.AppDialog(
        overline = "UPDATE",
        title = "Skyfall build $build is ready",
        onDismiss = onLater,
        buttons = listOf(
            app.tvplayer.ui.components.DialogButton("Update now", primary = true, onClick = onUpdate),
            app.tvplayer.ui.components.DialogButton("Later", onClick = onLater),
        ),
    ) {
        Label(
            text = "Update now downloads and installs it (a minute or so); Skyfall opens again afterwards. " +
                "Later leaves it in Settings › Updates and diagnostics.",
            style = AppType.body,
            color = AppTheme.colors.textDim,
            maxLines = 3,
        )
    }
}

/** "Starting now": a reminder's programme is about to start. */
@Composable
internal fun ReminderPopup(reminder: Reminder, onWatch: () -> Unit, onDismiss: () -> Unit) {
    val colors = AppTheme.colors
    val now = System.currentTimeMillis()
    app.tvplayer.ui.components.AppDialog(
        overline = if (now >= reminder.start) "REMINDER · STARTED AT ${clockTime(reminder.start)}" else "REMINDER · STARTS AT ${clockTime(reminder.start)}",
        title = reminder.title,
        onDismiss = onDismiss,
        buttons = listOf(
            app.tvplayer.ui.components.DialogButton("Watch now", primary = true, onClick = onWatch),
            app.tvplayer.ui.components.DialogButton("Dismiss", onClick = onDismiss),
        ),
    ) {
        androidx.compose.foundation.layout.Row(
            horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            app.tvplayer.ui.components.Logo(url = reminder.channelLogo, modifier = Modifier.size(width = 72.dp, height = 48.dp))
            Label(text = reminder.channelName, style = AppType.title, color = colors.textDim)
        }
        reminder.description?.let { Label(text = it, style = AppType.body, color = colors.textDim, maxLines = 2) }
    }
}

/** "Tonight 21:00 · S3 E2" (after 5pm), "Today 14:00 · S3 E2", or "Out now · S3 E2" once it has aired. */
internal fun airingCaption(episode: app.tvplayer.core.extras.NextEpisode, now: Long = System.currentTimeMillis()): String {
    val at = java.time.Instant.ofEpochMilli(episode.airsAt).atZone(java.time.ZoneId.systemDefault())
    val time = "%02d:%02d".format(at.hour, at.minute)
    val word = when {
        episode.airsAt <= now -> "Out now"
        at.hour >= 17 -> "Tonight $time"
        else -> "Today $time"
    }
    return listOf(word, episode.code).filter { it.isNotBlank() }.joinToString(" · ")
}
