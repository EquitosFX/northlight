package app.tvplayer.core.vod

/**
 * Copies of the same film or series in different qualities and languages ("EN - Dune (2021) [4K]",
 * "Dune 2021 FHD", "FR - Dune"), gathered into one title. The version played first is English (or
 * with no language marked) at the best quality; the rest are kept to choose from, or to fall back on.
 */
object VodVersions {
    private val ENGLISH = setOf("EN", "ENG", "ENGLISH", "UK", "GB", "US", "USA", "EN-US", "EN-GB", "AU", "CA", "IE", "NZ")
    private val LANGUAGES = setOf(
        "FR", "DE", "ES", "IT", "PT", "BR", "NL", "PL", "TR", "AR", "HI", "RU", "SE", "SV", "NO", "DK", "DA", "FI", "GR",
        "RO", "HU", "CZ", "CS", "SK", "KO", "KR", "JP", "JA", "ZH", "CN", "TW", "VI", "TH", "ID", "MS", "FA", "HE", "IL",
        "UA", "UK-UA", "BG", "HR", "RS", "SR", "SL", "AL", "SQ", "MK", "LT", "LV", "EE", "PK", "IN", "TA", "TE", "ML",
        "VOSTFR", "LAT", "LATINO", "CAST", "DUBBED", "MULTI-SUB", "EX-YU", "YU", "KU", "SO",
    )

    /** Each name read once (reading one takes several pattern matches, and lists hold thousands). */
    private val parsed = object : LinkedHashMap<String, ShownName>(4096, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ShownName>?) = size > 20_000
    }

    /**
     * [raw] as shown, remembered. (Read outside the lock: a category's thousands of names being gathered in the
     * background never keep the screen waiting for the few it's drawing.)
     */
    fun shown(raw: String): ShownName =
        synchronized(parsed) { parsed[raw] } ?: DisplayName.of(raw).also { synchronized(parsed) { parsed[raw] = it } }

    /** Forgets the names read, when memory is short: they're simply read again. */
    fun giveBack() = synchronized(parsed) { parsed.clear() }

    /** The tidy name, without the provider's language, quality and year marks ("EN - From (2022) 4K" → "From"). */
    fun title(raw: String): String = shown(raw).title

    /** What makes copies the same title: its tidy name. */
    fun key(raw: String): String = keyOf(shown(raw))

    private fun keyOf(name: ShownName): String = name.title.lowercase().filter(Char::isLetterOrDigit)

    /** 4 for 4K, 3 for FHD (1080p), 2 for HD (720p) or unmarked, 1 for SD. */
    fun quality(raw: String): Int = qualityOf(shown(raw))

    private fun qualityOf(name: ShownName): Int {
        val tags = name.tags
        return when {
            "4K" in tags -> 4
            "FHD" in tags -> 3
            "SD" in tags -> 1
            else -> 2
        }
    }

    /** 2 for marked English, 1 for no language marked, 0 for another language. */
    fun english(raw: String): Int = englishOf(shown(raw))

    private fun englishOf(name: ShownName): Int {
        val tags = name.tags.map { it.uppercase() }
        return when {
            tags.any { it in ENGLISH } -> 2
            tags.any { it in LANGUAGES } -> 0
            else -> 1
        }
    }

    /**
     * The order versions are tried in: English (or no language marked) before other languages, then
     * the best quality, then marked English before unmarked, then as listed.
     */
    fun <T> best(items: List<T>, name: (T) -> String): List<T> = order(items) { shown(name(it)) }

    private fun <T> order(items: List<T>, read: (T) -> ShownName): List<T> {
        class Copy(val item: T, val english: Int, val quality: Int)
        return items.map { item -> read(item).let { Copy(item, englishOf(it), qualityOf(it)) } }.sortedWith(
            compareByDescending<Copy> { if (it.english == 0) 0 else 1 }.thenByDescending { it.quality }.thenByDescending { it.english },
        ).map { it.item }
    }

    /**
     * [items] with copies of the same title gathered: each title once, at the place its first copy
     * appeared, as its best version; with every version (best first) for titles that have several.
     * Copies with different years are different titles (a remake), except copies with no year, which
     * join the one year-group of their title when there's exactly one.
     */
    fun <T> gather(items: List<T>, name: (T) -> String): List<Pair<T, List<T>>> = gather(items, remember = true, name)

    /** The same; [remember]: whether the names read are kept for next time (not when going through the whole library). */
    fun <T> gather(items: List<T>, remember: Boolean, name: (T) -> String): List<Pair<T, List<T>>> {
        // (Each name is read, and its key made, once.)
        val read = ArrayList<ShownName>(items.size)
        val keys = ArrayList<String>(items.size)
        val yearsByTitle = HashMap<String, MutableSet<Int>>()
        for (item in items) {
            val raw = name(item)
            val shown = if (remember) shown(raw) else synchronized(parsed) { parsed[raw] } ?: DisplayName.of(raw)
            val key = keyOf(shown)
            read += shown
            keys += key
            shown.year?.let { yearsByTitle.getOrPut(key) { HashSet(2) } += it }
        }
        val groups = LinkedHashMap<String, MutableList<Int>>()
        for (i in items.indices) {
            val title = keys[i]
            if (title.isEmpty()) {
                groups.getOrPut("\u0000" + groups.size) { ArrayList(1) } += i
                continue
            }
            val year = read[i].year ?: yearsByTitle[title]?.singleOrNull()
            groups.getOrPut("$title|${year ?: ""}") { ArrayList(2) } += i
        }
        return groups.values.map { copies ->
            val ordered = if (copies.size > 1) order(copies) { read[it] } else copies
            items[ordered.first()] to ordered.map(items::get)
        }
    }

    /** "4K · EN", or "" when nothing is marked. */
    fun label(raw: String): String = shown(raw).tagLine
}
