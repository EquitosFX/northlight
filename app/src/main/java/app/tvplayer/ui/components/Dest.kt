package app.tvplayer.ui.components

/** The app's sections. */
enum class Dest(val label: String) {
    HOME("Home"),
    GUIDE("TV guide"),
    RECENTS("Recents"),
    FILMS("Films"),
    SERIES("Series"),
    DOCUMENTARIES("Documentaries"),
    SEARCH("Search"),
    MOVIE_NIGHT("Movie Night Quiz"),
    MY_LIST("My list"),
    SETTINGS("Settings"),
    SPORT("Sport"),
    /** The Holiday Collection (in season, from Home; not in the menu). */
    CHRISTMAS("Holiday collection"),
}
