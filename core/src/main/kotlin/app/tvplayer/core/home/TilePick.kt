package app.tvplayer.core.home

/** A tile the viewer picked on a page of rows: which row and tile it was, and where they stood then. */
data class TilePick(val row: String, val tile: String, val rowAt: Int, val tileAt: Int)

/** A row as it is now: its name, and what each of its tiles is. */
class TileRow(val id: String, val tiles: List<String>)

/** Where a tile is among the rows as they are now. */
data class TileSpot(val rowAt: Int, val tileAt: Int)

object TilePicks {
    /** Where the very tile that was picked is now (rows change: a film just watched moves to the front of its row). */
    fun find(rows: List<TileRow>, pick: TilePick): TileSpot? {
        val rowAt = rows.indexOfFirst { it.id == pick.row }
        if (rowAt < 0) return null
        val tileAt = rows[rowAt].tiles.indexOf(pick.tile)
        return if (tileAt < 0) null else TileSpot(rowAt, tileAt)
    }

    /**
     * Where the highlight goes for [pick]: that tile; if it has gone, the one now in its place (else the last
     * of its row); if the whole row has gone, the start of the row now in its place. Null with no tiles at all.
     */
    fun landing(rows: List<TileRow>, pick: TilePick): TileSpot? {
        find(rows, pick)?.let { return it }
        val rowAt = rows.indexOfFirst { it.id == pick.row }
        if (rowAt >= 0 && rows[rowAt].tiles.isNotEmpty()) return TileSpot(rowAt, pick.tileAt.coerceIn(0, rows[rowAt].tiles.lastIndex))
        val filled = rows.indices.filter { rows[it].tiles.isNotEmpty() }
        return (filled.firstOrNull { it >= pick.rowAt } ?: filled.lastOrNull())?.let { TileSpot(it, 0) }
    }
}
