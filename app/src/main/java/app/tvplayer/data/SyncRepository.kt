package app.tvplayer.data

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import app.tvplayer.core.mylist.MyListJson
import app.tvplayer.core.mylist.WatchItem
import app.tvplayer.core.sync.SyncEntry
import app.tvplayer.core.sync.SyncLock
import app.tvplayer.core.sync.SyncMerge
import app.tvplayer.data.db.AppDatabase
import app.tvplayer.data.db.FavouriteEntity
import app.tvplayer.data.db.ProgressEntity
import app.tvplayer.ui.components.attempt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.BufferedInputStream
import java.io.File
import java.io.OutputStream
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** Another of the viewer's boxes, found on the home network. */
data class SyncPeer(val name: String, val host: String, val port: Int, val lastSynced: Long? = null)

/**
 * Keeps favourites (and their order), My list, Continue watching and viewing habits the same on all
 * the viewer's boxes on the home network. Each box with the same sync code (Settings › Backup) finds
 * the others by itself and swaps changes every couple of minutes, and soon after anything changes.
 * Everything sent is locked with the sync code. Playlists, sign-in details and settings stay on each box.
 */
class SyncRepository(
    private val context: Context,
    private val db: AppDatabase,
    private val myList: MyListRepository,
    private val channels: ChannelsRepository,
    private val http: OkHttpClient,
    private val scope: CoroutineScope,
) {
    private val prefs = context.getSharedPreferences("sync", Context.MODE_PRIVATE)
    private val dir = File(context.filesDir, "sync")
    private val lock = Mutex()

    private val codeState = MutableStateFlow(prefs.getString(CODE, null))
    /** The sync code shared by the viewer's boxes, or null when syncing is off on this box. */
    val code: StateFlow<String?> = codeState

    private val peerState = MutableStateFlow<List<SyncPeer>>(emptyList())
    /** The other boxes found with the same code. */
    val peers: StateFlow<List<SyncPeer>> = peerState

    private val statusState = MutableStateFlow<String?>(null)
    /** What happened last, in plain words, for Settings. */
    val status: StateFlow<String?> = statusState

    private val boxName: String = runCatching {
        android.provider.Settings.Global.getString(context.contentResolver, "device_name")
    }.getOrNull()?.takeIf { it.isNotBlank() } ?: android.os.Build.MODEL.orEmpty().ifBlank { "TV box" }

    /** Starts syncing with a new code (shown to type on the other boxes). */
    fun startNew(): String = SyncLock.newCode().also(::useCode)

    /** Joins the boxes already syncing with [typed]; false if it isn't a code. */
    fun join(typed: String): Boolean {
        val code = SyncLock.normalise(typed)
        if (code.length != 6) return false
        useCode(code)
        return true
    }

    fun stop() {
        prefs.edit().remove(CODE).apply()
        codeState.value = null
        peerState.value = emptyList()
        statusState.value = null
    }

    private fun useCode(code: String) {
        prefs.edit().putString(CODE, code).apply()
        codeState.value = code
        statusState.value = "Looking for your other boxes…"
        nudge()
    }

    private val nudges = MutableStateFlow(0)
    /** Asks for a sync soon (after something changed here, or "Sync now"). */
    fun nudge() {
        nudges.value++
    }

    /** Bumps when the network's discovery finds a box, which may be one already synced with. */
    private val arrivals = MutableStateFlow(0)

    private val leaving = AtomicInteger()
    @Volatile private var lastLeft: Pair<String, Long>? = null

    /**
     * A film or episode was paused or stopped at [positionMs]: the other boxes hear once, about now, so
     * it can be picked up there. (While it plays, its place only goes with the regular sync.) Pausing and
     * then stopping at the same place counts once. It has its own job, not [run]'s, because leaving
     * Skyfall in the middle of a film ends [run] at that very moment.
     */
    fun placeLeft(url: String, positionMs: Long) {
        val code = codeState.value ?: return
        val place = url to positionMs
        if (place == lastLeft) return
        lastLeft = place
        val turn = leaving.incrementAndGet()
        scope.launch {
            // The place itself is saved in this time, and only the last of several quick presses counts.
            delay(PLACE_SETTLE_MILLIS)
            if (turn == leaving.get() && codeState.value == code) syncAll(SyncLock(code))
        }
    }

    /**
     * While Skyfall is open: offers this box to the others, finds them, and syncs every couple of
     * minutes and soon after any change. Returns when cancelled (Skyfall closed or syncing turned off).
     */
    @OptIn(FlowPreview::class)
    suspend fun run() {
        codeState.collectLatestCode { code ->
            val syncLock = SyncLock(code)
            coroutineScope {
                val server = runCatching { ServerSocket(PORT) }.getOrElse { runCatching { ServerSocket(0) }.getOrNull() }
                if (server == null) {
                    statusState.value = "Couldn't open the connection for syncing on this box."
                    return@coroutineScope
                }
                launch(Dispatchers.IO) {
                    while (isActive && !server.isClosed) {
                        val client = runCatching { server.accept() }.getOrNull() ?: break
                        launch { runCatching { serve(client, syncLock) } }
                    }
                }
                val nsd = runCatching { context.getSystemService(Context.NSD_SERVICE) as? NsdManager }.getOrNull()
                val registration = nsd?.let { register(it, server.localPort, syncLock.group) }
                val discovery = nsd?.let { discover(it, syncLock.group) }
                // Changes here: favourites, their order, My list, Continue watching. What each holds to begin
                // with is dropped: the sync at opening (below) takes that.
                launch {
                    merge(
                        db.favourites().observeKeys().distinctUntilChanged().drop(1),
                        myList.watchlist.drop(1),
                        FavouriteOrder.order.drop(1),
                        // Which titles, not how far through: a film saves its place every ten seconds, and
                        // each save would otherwise be a sync on every box. In any order, or two boxes both
                        // playing would keep setting each other off.
                        channels.continueWatching.map { list -> list.mapTo(HashSet()) { it.url } }.distinctUntilChanged().drop(1),
                    ).debounce(CHANGE_SETTLE_MILLIS)
                        // Not what a sync has just brought in (heard of a moment after it was written).
                        .collect { if (System.currentTimeMillis() - appliedAt > CHANGE_SETTLE_MILLIS + ECHO_MILLIS) nudge() }
                }
                // (Both start with a value that isn't a request.)
                launch {
                    nudges.drop(1).debounce(1_000).collect { syncAll(syncLock) }
                }
                launch {
                    arrivals.drop(1).debounce(1_000).collect { syncAll(syncLock, newcomersOnly = true) }
                }
                try {
                    while (isActive) {
                        syncAll(syncLock)
                        delay(EVERY_MILLIS)
                    }
                } finally {
                    runCatching { server.close() }
                    runCatching { registration?.let { nsd.unregisterService(it) } }
                    runCatching { discovery?.let { nsd.stopServiceDiscovery(it) } }
                }
            }
        }
    }

    private suspend fun StateFlow<String?>.collectLatestCode(block: suspend (String) -> Unit) {
        collectLatest { code -> if (code != null) block(code) }
    }

    @Volatile private var appliedAt = 0L

    // ---- Finding the other boxes ----

    private fun register(nsd: NsdManager, port: Int, group: String): NsdManager.RegistrationListener? = runCatching {
        val info = NsdServiceInfo().apply {
            serviceName = "Skyfall $group ${boxName.take(30)}"
            serviceType = SERVICE
            setPort(port)
        }
        val listener = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(info: NsdServiceInfo) { ownName = info.serviceName }
            override fun onRegistrationFailed(info: NsdServiceInfo, code: Int) {}
            override fun onServiceUnregistered(info: NsdServiceInfo) {}
            override fun onUnregistrationFailed(info: NsdServiceInfo, code: Int) {}
        }
        nsd.registerService(info, NsdManager.PROTOCOL_DNS_SD, listener)
        listener
    }.getOrNull()

    @Volatile private var ownName: String? = null

    private fun discover(nsd: NsdManager, group: String): NsdManager.DiscoveryListener? = runCatching {
        val resolving = java.util.concurrent.Executors.newSingleThreadExecutor()
        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(type: String) {}
            override fun onDiscoveryStopped(type: String) { resolving.shutdown() }
            override fun onStartDiscoveryFailed(type: String, code: Int) {}
            override fun onStopDiscoveryFailed(type: String, code: Int) {}
            override fun onServiceLost(info: NsdServiceInfo) {}
            override fun onServiceFound(info: NsdServiceInfo) {
                val name = info.serviceName ?: return
                // Only boxes with the same code (named by the code's group tag), and never this one.
                if (!name.startsWith("Skyfall $group") || name == ownName) return
                // One look-up at a time (older Android allows no more).
                resolving.execute { resolve(nsd, info) }
            }
        }
        nsd.discoverServices(SERVICE, NsdManager.PROTOCOL_DNS_SD, listener)
        listener
    }.getOrNull()

    @Suppress("DEPRECATION")
    private fun resolve(nsd: NsdManager, info: NsdServiceInfo) {
        val done = java.util.concurrent.CountDownLatch(1)
        runCatching {
            nsd.resolveService(info, object : NsdManager.ResolveListener {
                override fun onResolveFailed(info: NsdServiceInfo, code: Int) = done.countDown()
                override fun onServiceResolved(info: NsdServiceInfo) {
                    val host = info.host?.hostAddress
                    if (host != null && info.serviceName != ownName) {
                        val name = info.serviceName.split(' ', limit = 3).getOrNull(2).orEmpty().ifBlank { "Another box" }
                        val found = SyncPeer(name, host, info.port, peerState.value.firstOrNull { it.host == host }?.lastSynced)
                        peerState.value = (peerState.value.filterNot { it.host == host } + found).sortedBy { it.name }
                        rememberPeer(found)
                        arrivals.value++
                    }
                    done.countDown()
                }
            })
        }.onFailure { done.countDown() }
        done.await(10, TimeUnit.SECONDS)
    }

    /** Boxes found before, tried even if the network's discovery is slow to find them again. */
    private fun rememberPeer(peer: SyncPeer) {
        val known = knownPeers().filterNot { it.host == peer.host } + peer
        prefs.edit().putString(PEERS, known.takeLast(8).joinToString("\n") { "${it.name}\t${it.host}\t${it.port}" }).apply()
    }

    private fun knownPeers(): List<SyncPeer> = prefs.getString(PEERS, null)?.lines()?.mapNotNull { line ->
        val parts = line.split('\t')
        if (parts.size != 3) null else parts[2].toIntOrNull()?.let { SyncPeer(parts[0], parts[1], it) }
    }.orEmpty()

    // ---- Swapping changes ----

    /** One sync at a time, however many things ask for one. */
    private val syncing = Mutex()

    /** Syncs with every box known, or ([newcomersOnly]) just those not synced with in the last couple of minutes. */
    private suspend fun syncAll(syncLock: SyncLock, newcomersOnly: Boolean = false) = syncing.withLock {
        withContext(Dispatchers.IO) { syncEach(syncLock, newcomersOnly) }
    }

    private suspend fun syncEach(syncLock: SyncLock, newcomersOnly: Boolean) {
        val now = System.currentTimeMillis()
        val targets = (peerState.value + knownPeers()).distinctBy { it.host }
            .filterNot { newcomersOnly && it.lastSynced != null && now - it.lastSynced in 0..EVERY_MILLIS }
        if (targets.isEmpty()) {
            // Found by the network, but the sync at opening had already been to them.
            if (newcomersOnly) return
            statusState.value = "Looking for your other boxes… Turn on syncing with this code on them too."
            return
        }
        var reached = 0
        for (peer in targets) {
            val ok = attempt { exchangeWith(peer, syncLock) }.getOrDefault(false)
            if (ok) {
                reached++
                val updated = peer.copy(lastSynced = System.currentTimeMillis())
                peerState.value = (peerState.value.filterNot { it.host == peer.host } + updated).sortedBy { it.name }
            }
        }
        statusState.value = when {
            reached > 0 -> null
            else -> "Couldn't reach your other boxes just now. Is Skyfall open on them, on the same network?"
        }
    }

    private suspend fun exchangeWith(peer: SyncPeer, syncLock: SyncLock): Boolean {
        val mine = lock.withLock { snapshot(refresh()) }
        val body = syncLock.seal(mine.toString().toByteArray()).toRequestBody(BYTES)
        val request = Request.Builder().url("http://${peer.host}:${peer.port}/sync").post(body).build()
        val client = http.newBuilder().connectTimeout(4, TimeUnit.SECONDS).readTimeout(20, TimeUnit.SECONDS).build()
        val reply = client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) return false
            response.body?.bytes() ?: return false
        }
        val opened = syncLock.open(reply) ?: return false
        val theirs = SyncMerge.parse(String(opened, Charsets.UTF_8))
        lock.withLock { take(theirs) }
        return true
    }

    /** Another box sent its changes: take them in and send back this box's (now merged) state. */
    private fun serve(client: Socket, syncLock: SyncLock): Unit = client.use {
        client.soTimeout = 20_000
        val input = BufferedInputStream(client.getInputStream())
        val requestLine = readLine(input) ?: return
        val headers = generateSequence { readLine(input)?.takeIf { it.isNotEmpty() } }.toList()
        val out = client.getOutputStream()
        if (!requestLine.startsWith("POST /sync ")) return send(out, 404, ByteArray(0))
        val length = headers.firstOrNull { it.startsWith("Content-Length:", ignoreCase = true) }?.substringAfter(':')?.trim()?.toIntOrNull() ?: 0
        if (length <= 0 || length > MAX_BODY) return send(out, 400, ByteArray(0))
        val body = ByteArray(length)
        var read = 0
        while (read < length) {
            val n = input.read(body, read, length - read)
            if (n < 0) break
            read += n
        }
        // Not sealed with this code: not one of the viewer's boxes.
        val opened = syncLock.open(body.copyOf(read)) ?: return send(out, 403, ByteArray(0))
        val theirs = SyncMerge.parse(String(opened, Charsets.UTF_8))
        val reply = runBlocking { lock.withLock { take(theirs) } }
        send(out, 200, syncLock.seal(reply.toString().toByteArray()))
        val sender = theirs["box"]?.jsonPrimitive?.content
        val host = client.inetAddress?.hostAddress
        if (sender != null && host != null) {
            val known = peerState.value.firstOrNull { it.host == host }
            val updated = SyncPeer(sender, host, known?.port ?: PORT, System.currentTimeMillis())
            peerState.value = (peerState.value.filterNot { it.host == host } + updated).sortedBy { it.name }
        }
    }

    // ---- This box's state ----

    private class State(
        val favourites: Map<String, SyncEntry>,
        val order: Map<String, SyncEntry>,
        val list: Map<String, SyncEntry>,
        val progress: Map<String, SyncEntry>,
    )

    /** Which playlist a portable name ("a1b2c3d4e5|channel") is on this box, by its address and user. */
    private suspend fun playlistTags(): Map<Long, String> = db.playlists().getAllBlocking().associate { p ->
        val text = listOf(p.type, p.address.trim().trimEnd('/').lowercase(), p.username.orEmpty().trim()).joinToString("|")
        p.id to MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).take(5).joinToString("") { "%02x".format(it) }
    }

    private fun portable(key: String, tags: Map<Long, String>): String? {
        val id = key.substringBefore('|').toLongOrNull() ?: return null
        return (tags[id] ?: return null) + "|" + key.substringAfter('|')
    }

    private fun local(key: String, ids: Map<String, Long>): String? =
        ids[key.substringBefore('|')]?.let { "$it|" + key.substringAfter('|') }

    /** This box's state with its own changes since last time stamped in. */
    private suspend fun refresh(): State {
        val now = System.currentTimeMillis()
        val tags = playlistTags()
        val mine = tags.values.toSet()
        val owns: (String) -> Boolean = { it.substringBefore('|') in mine }
        val favourites = db.favourites().allKeys().mapNotNull { portable(it, tags) }.associateWith { "" }
        val order = FavouriteOrder.order.value.mapNotNull { portable(it, tags) }
        val list = myList.watchlist.value.associate { it.key to MyListJson.encodeWatchlist(listOf(it)) }
        val places = db.progress().all()
        val progress = places.associate { it.url to encodeProgress(it) }
        val addedAt = myList.watchlist.value.associate { it.key to it.addedAt }
        val updatedAt = places.associate { it.url to it.updatedAt }
        val week = now - PRUNE_MILLIS
        val state = State(
            favourites = SyncMerge.prune(SyncMerge.stamp(load("favourites"), favourites, now, owns = owns), week),
            order = SyncMerge.stamp(load("order"), if (order.isEmpty()) emptyMap() else mapOf("order" to order.joinToString("\n")), now),
            list = SyncMerge.prune(SyncMerge.stamp(load("list"), list, now, stampOf = { key, _ -> addedAt[key] ?: now }), week),
            progress = SyncMerge.prune(SyncMerge.stamp(load("progress"), progress, now, stampOf = { key, _ -> updatedAt[key] ?: now }), week),
        )
        save(state)
        return state
    }

    private fun snapshot(state: State): JsonObject = buildJsonObject {
        put("box", boxName)
        put("fav", SyncMerge.encode(state.favourites))
        put("order", SyncMerge.encode(state.order))
        put("list", SyncMerge.encode(state.list))
        put("prog", SyncMerge.encode(state.progress))
        put("habits", buildJsonObject { ViewingHabits.export().forEach { (k, v) -> put(k, v) } })
    }

    /** Merges another box's state into this one's, puts the result into effect here, and returns it to send back. */
    private suspend fun take(theirs: JsonObject): JsonObject {
        val mine = refresh()
        val merged = State(
            favourites = SyncMerge.merge(mine.favourites, SyncMerge.decode(theirs["fav"] as? JsonObject)),
            order = SyncMerge.merge(mine.order, SyncMerge.decode(theirs["order"] as? JsonObject)),
            list = SyncMerge.merge(mine.list, SyncMerge.decode(theirs["list"] as? JsonObject)),
            progress = SyncMerge.merge(mine.progress, SyncMerge.decode(theirs["prog"] as? JsonObject)),
        )
        (theirs["habits"] as? JsonObject)?.let { habits ->
            ViewingHabits.merge(habits.mapNotNull { (k, v) -> (v as? JsonPrimitive)?.content?.let { k to it } }.toMap())
        }
        applyState(merged)
        save(merged)
        return snapshot(merged)
    }

    private suspend fun applyState(state: State) {
        appliedAt = System.currentTimeMillis()
        val tags = playlistTags()
        val ids = tags.entries.associate { (id, tag) -> tag to id }
        // Favourites.
        val have = db.favourites().allKeys().toSet()
        val now = System.currentTimeMillis()
        for ((key, entry) in state.favourites) {
            val localKey = local(key, ids) ?: continue
            if (entry.present && localKey !in have) db.favourites().add(FavouriteEntity(localKey, now))
            if (!entry.present && localKey in have) db.favourites().remove(localKey)
        }
        // Their order.
        val order = state.order["order"]
        val wanted = if (order?.present == true) order.value.lines().mapNotNull { local(it, ids) } else emptyList()
        if (wanted != FavouriteOrder.order.value) FavouriteOrder.save(wanted)
        // My list, newest first.
        val list = state.list.values.filter { it.present }.flatMap { MyListJson.decodeWatchlist(it.value) }.sortedByDescending { it.addedAt }
        myList.setWatchlist(list)
        // Continue watching: the most recent position of each.
        val saved = db.progress().all().associateBy { it.url }
        for ((url, entry) in state.progress) {
            val current = saved[url]
            if (entry.present) {
                val theirs = decodeProgress(url, entry.value) ?: continue
                if (current == null || theirs.updatedAt > current.updatedAt) db.progress().save(theirs)
            } else if (current != null) {
                db.progress().delete(url)
            }
        }
        // Again now it's all written: on a slow box that can take a while.
        appliedAt = System.currentTimeMillis()
    }

    private fun encodeProgress(p: ProgressEntity): String = buildJsonArray {
        add(JsonPrimitive(p.title))
        add(JsonPrimitive(p.poster.orEmpty()))
        add(JsonPrimitive(p.userAgent.orEmpty()))
        add(JsonPrimitive(p.referrer.orEmpty()))
        add(JsonPrimitive(p.positionMs))
        add(JsonPrimitive(p.durationMs))
        add(JsonPrimitive(p.updatedAt))
    }.toString()

    private fun decodeProgress(url: String, text: String): ProgressEntity? = runCatching {
        val a = kotlinx.serialization.json.Json.parseToJsonElement(text).jsonArray.map { it.jsonPrimitive.content }
        ProgressEntity(
            url = url,
            title = a[0],
            poster = a[1].ifEmpty { null },
            userAgent = a[2].ifEmpty { null },
            referrer = a[3].ifEmpty { null },
            positionMs = a[4].toLong(),
            durationMs = a[5].toLong(),
            updatedAt = a[6].toLong(),
        )
    }.getOrNull()

    /** What each file holds, so one is read once and written only when it changes. Used under [lock]. */
    private val kept = HashMap<String, Map<String, SyncEntry>>()

    private fun load(name: String): Map<String, SyncEntry> = kept.getOrPut(name) {
        runCatching { SyncMerge.decode(SyncMerge.parse(File(dir, "$name.json").readText())) }.getOrDefault(emptyMap())
    }

    /** Files whose last write failed (a full box): tried again at the next sync. */
    private val unwritten = HashSet<String>()

    private fun save(state: State) {
        dir.mkdirs()
        for ((name, map) in listOf("favourites" to state.favourites, "order" to state.order, "list" to state.list, "progress" to state.progress)) {
            if (kept[name] == map && name !in unwritten) continue
            kept[name] = map
            val written = runCatching {
                val temp = File(dir, "$name.json.tmp")
                temp.writeText(SyncMerge.encode(map).toString())
                temp.renameTo(File(dir, "$name.json"))
            }.getOrDefault(false)
            if (written) unwritten -= name else unwritten += name
        }
    }

    private fun readLine(input: BufferedInputStream): String? {
        val bytes = java.io.ByteArrayOutputStream()
        while (true) {
            val b = input.read()
            if (b < 0) return if (bytes.size() == 0) null else bytes.toString(Charsets.UTF_8.name())
            if (b == '\n'.code) return bytes.toString(Charsets.UTF_8.name()).trimEnd('\r')
            bytes.write(b)
            if (bytes.size() > 8_192) return null
        }
    }

    private fun send(out: OutputStream, status: Int, body: ByteArray) {
        val reason = when (status) { 200 -> "OK"; 400 -> "Bad Request"; 403 -> "Forbidden"; else -> "Not Found" }
        out.write("HTTP/1.1 $status $reason\r\nContent-Type: application/octet-stream\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n".toByteArray())
        out.write(body)
        out.flush()
    }

    private companion object {
        const val CODE = "code"
        const val PEERS = "peers"
        const val PORT = 8688
        const val SERVICE = "_skyfall._tcp."
        const val MAX_BODY = 20_000_000
        const val EVERY_MILLIS = 120_000L
        const val CHANGE_SETTLE_MILLIS = 5_000L
        const val ECHO_MILLIS = 1_000L
        const val PLACE_SETTLE_MILLIS = 1_500L
        const val PRUNE_MILLIS = 30L * 24 * 3_600_000L
        val BYTES = "application/octet-stream".toMediaType()
    }
}
