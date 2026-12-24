package app.tvplayer.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke

/** A section's icon for the menu: simple line drawings, all on the same 24 by 24 grid. */
@Composable
fun MenuIcon(dest: Dest, tint: Color, modifier: Modifier = Modifier) {
    Canvas(modifier) { drawMenuIcon(dest, tint) }
}

private fun DrawScope.drawMenuIcon(dest: Dest, tint: Color) {
    val u = size.minDimension / 24f
    val stroke = Stroke(width = 1.9f * u, cap = StrokeCap.Round, join = StrokeJoin.Round)
    fun at(x: Float, y: Float) = Offset(x * u, y * u)
    fun line(x1: Float, y1: Float, x2: Float, y2: Float) = drawLine(tint, at(x1, y1), at(x2, y2), strokeWidth = stroke.width, cap = StrokeCap.Round)
    fun box(x: Float, y: Float, w: Float, h: Float, r: Float = 2f) =
        drawRoundRect(tint, at(x, y), Size(w * u, h * u), CornerRadius(r * u), style = stroke)
    fun ring(x: Float, y: Float, r: Float) = drawCircle(tint, r * u, at(x, y), style = stroke)
    fun shape(vararg points: Float, close: Boolean = true, fill: Boolean = false) {
        val path = Path()
        path.moveTo(points[0] * u, points[1] * u)
        for (i in 2 until points.size step 2) path.lineTo(points[i] * u, points[i + 1] * u)
        if (close) path.close()
        if (fill) drawPath(path, tint) else drawPath(path, tint, style = stroke)
    }
    when (dest) {
        Dest.HOME -> {
            shape(3f, 11.5f, 12f, 4f, 21f, 11.5f, close = false)
            shape(5.5f, 10f, 5.5f, 20f, 18.5f, 20f, 18.5f, 10f, close = false)
        }
        // Rows of listings.
        Dest.GUIDE -> {
            box(3f, 4f, 18f, 16f)
            line(3f, 9.5f, 21f, 9.5f)
            line(3f, 14.8f, 21f, 14.8f)
            line(9.5f, 9.5f, 9.5f, 20f)
        }
        // A clock.
        Dest.RECENTS -> {
            ring(12f, 12f, 8.7f)
            line(12f, 7f, 12f, 12f)
            line(12f, 12f, 15.5f, 14f)
        }
        // A strip of film.
        Dest.FILMS -> {
            box(3f, 4.5f, 18f, 15f)
            line(7.5f, 4.5f, 7.5f, 19.5f)
            line(16.5f, 4.5f, 16.5f, 19.5f)
            line(3f, 12f, 7.5f, 12f)
            line(16.5f, 12f, 21f, 12f)
        }
        // A television with an aerial.
        Dest.SERIES -> {
            box(3f, 8f, 18f, 12f)
            line(12f, 8f, 8f, 3.5f)
            line(12f, 8f, 16f, 3.5f)
        }
        // A globe.
        Dest.DOCUMENTARIES -> {
            ring(12f, 12f, 8.7f)
            line(3.5f, 12f, 20.5f, 12f)
            drawOval(tint, at(8f, 3.3f), Size(8f * u, 17.4f * u), style = stroke)
        }
        // A cup.
        Dest.SPORT -> {
            shape(7f, 4f, 17f, 4f, 16.3f, 11f, 12f, 14.2f, 7.7f, 11f)
            shape(7f, 5.8f, 3.6f, 5.8f, 4.6f, 9.6f, 7.4f, 10.2f, close = false)
            shape(17f, 5.8f, 20.4f, 5.8f, 19.4f, 9.6f, 16.6f, 10.2f, close = false)
            line(12f, 14.2f, 12f, 19.5f)
            line(8f, 20f, 16f, 20f)
        }
        Dest.SEARCH -> {
            ring(10.5f, 10.5f, 6.6f)
            line(15.4f, 15.4f, 20.5f, 20.5f)
        }
        // A bookmark.
        Dest.MY_LIST -> shape(6f, 3.8f, 18f, 3.8f, 18f, 20.4f, 12f, 16f, 6f, 20.4f)
        // A ticket's question: a circle with a play mark.
        Dest.MOVIE_NIGHT -> {
            ring(12f, 12f, 8.7f)
            shape(10f, 8.4f, 15.8f, 12f, 10f, 15.6f, fill = true)
        }
        // Sliders.
        Dest.SETTINGS -> {
            line(4f, 7f, 20f, 7f)
            line(4f, 12f, 20f, 12f)
            line(4f, 17f, 20f, 17f)
            drawCircle(tint, 2.4f * u, at(9f, 7f))
            drawCircle(tint, 2.4f * u, at(15.5f, 12f))
            drawCircle(tint, 2.4f * u, at(7.5f, 17f))
        }
        Dest.CHRISTMAS -> {
            line(12f, 3f, 12f, 21f)
            line(4.2f, 7.5f, 19.8f, 16.5f)
            line(4.2f, 16.5f, 19.8f, 7.5f)
        }
    }
}
