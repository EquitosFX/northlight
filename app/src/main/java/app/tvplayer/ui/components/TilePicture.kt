package app.tvplayer.ui.components

import android.graphics.drawable.BitmapDrawable
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import coil.compose.AsyncImage

/** Whether a tile's picture hides all of it (see [TilePicture] and [FocusSurface]). */
@Stable
class Covered {
    var whole by mutableStateOf(false)
        internal set
}

/**
 * The picture that fills a tile. Once it's there with nothing see-through in it, [covered] says so, and the tile's
 * own colour is no longer painted underneath: a slow graphics chip feels every layer painted over another, and a
 * page of tiles is half the screen.
 */
@Composable
fun TilePicture(
    model: Any?,
    covered: Covered,
    alignment: Alignment = Alignment.Center,
    /** What it's of, for the screen reader, where the tile doesn't say. */
    name: String? = null,
    onSuccess: (() -> Unit)? = null,
    onError: (() -> Unit)? = null,
) {
    AsyncImage(
        model = model,
        contentDescription = null,
        contentScale = ContentScale.Crop,
        alignment = alignment,
        onLoading = { covered.whole = false },
        onSuccess = { shown ->
            covered.whole = (shown.result.drawable as? BitmapDrawable)?.bitmap?.hasAlpha() == false
            onSuccess?.invoke()
        },
        onError = {
            covered.whole = false
            onError?.invoke()
        },
        modifier = if (name == null) Modifier.fillMaxSize() else Modifier.fillMaxSize().semantics { text = AnnotatedString(name) },
    )
}
