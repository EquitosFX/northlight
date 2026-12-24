package app.tvplayer.data

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.runBlocking
import java.io.BufferedInputStream
import java.io.OutputStream
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.security.SecureRandom

/**
 * A small web page on the home network, open only while Settings › Playlists › "Add from your phone"
 * is on screen: scan its QR code with a phone and type the playlist's details there instead of with the
 * remote. The address carries a random code, so nobody else on the network can stumble on it, and the
 * details go straight to this box (nowhere else).
 */
class PhoneLinkServer(
    private val scope: CoroutineScope,
    /** A playlist sent from the phone: Xtream (with [server], [username], [password]) or M3U (with [server] as its link). */
    private val onAdd: suspend (xtream: Boolean, name: String, server: String, username: String, password: String) -> Unit,
    /** Keys for online services sent from the phone (only the ones filled in); says what was saved. */
    private val onKeys: (suspend (Map<String, String>) -> String)? = null,
    /** How the playlist sent is getting on, as "busy|words", "ok|words" or "bad|words", for the phone to show. */
    private val progress: () -> String = { "" },
) {
    private var socket: ServerSocket? = null
    private var job: Job? = null
    private val code = buildString { val r = SecureRandom(); repeat(6) { append("abcdefghjkmnpqrstuvwxyz23456789"[r.nextInt(31)]) } }

    /** Starts the page; returns its address, or null if there's no network. */
    fun start(): String? {
        val ip = localAddress() ?: return null
        val server = runCatching { ServerSocket(PORT) }.getOrElse { runCatching { ServerSocket(0) }.getOrNull() } ?: return null
        socket = server
        job = scope.launch(Dispatchers.IO) {
            while (isActive && !server.isClosed) {
                val client = runCatching { server.accept() }.getOrNull() ?: break
                launch { runCatching { handle(client) } }
            }
        }
        return "http://$ip:${server.localPort}/$code"
    }

    fun stop() {
        runCatching { socket?.close() }
        job?.cancel()
    }

    private fun handle(client: Socket) = client.use {
        client.soTimeout = 15_000
        val input = BufferedInputStream(client.getInputStream())
        val requestLine = readLine(input) ?: return
        val headers = generateSequence { readLine(input)?.takeIf { it.isNotEmpty() } }.toList()
        val (method, path) = requestLine.split(" ").let { (it.getOrNull(0) ?: "") to (it.getOrNull(1) ?: "") }
        val out = client.getOutputStream()
        when {
            method == "GET" && path == "/$code" -> send(out, 200, "text/html; charset=utf-8", PAGE.replace("CODE", code).toByteArray())
            method == "GET" && path == "/$code/progress" -> send(out, 200, "text/plain; charset=utf-8", progress().toByteArray())
            method == "POST" && (path == "/$code/add" || path == "/$code/keys") -> {
                val length = headers.firstOrNull { it.startsWith("Content-Length:", ignoreCase = true) }
                    ?.substringAfter(':')?.trim()?.toIntOrNull() ?: 0
                if (length <= 0 || length > MAX_FORM) {
                    send(out, 400, "text/plain; charset=utf-8", "Nothing was sent.".toByteArray())
                    return
                }
                val body = ByteArray(length)
                var read = 0
                while (read < length) {
                    val n = input.read(body, read, length - read)
                    if (n < 0) break
                    read += n
                }
                val form = parseForm(String(body, 0, read, Charsets.UTF_8))
                if (path.endsWith("/keys")) {
                    val keys = form.filterKeys { it in KEY_FIELDS }.mapValues { it.value.trim() }.filterValues { it.isNotEmpty() }
                    val said = if (keys.isEmpty() || onKeys == null) "Nothing was filled in." else runBlocking { withContext(Dispatchers.Main) { onKeys.invoke(keys) } }
                    send(out, 200, "text/plain; charset=utf-8", said.toByteArray())
                    return
                }
                val xtream = form["type"] != "m3u"
                val server = form["server"].orEmpty().trim()
                val message = when {
                    server.isEmpty() -> "Enter the ${if (xtream) "server address" else "playlist link"}."
                    xtream && (form["username"].isNullOrBlank() || form["password"].isNullOrBlank()) -> "Enter the username and password."
                    else -> {
                        runBlocking { withContext(Dispatchers.Main) { onAdd(xtream, form["name"].orEmpty(), server, form["username"].orEmpty(), form["password"].orEmpty()) } }
                        "Sent. Adding it to Skyfall now…"
                    }
                }
                send(out, 200, "text/plain; charset=utf-8", message.toByteArray())
            }
            else -> send(out, 404, "text/plain", "Not found".toByteArray())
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

    private fun send(out: OutputStream, status: Int, type: String, body: ByteArray) {
        val reason = when (status) { 200 -> "OK"; 400 -> "Bad Request"; else -> "Not Found" }
        out.write("HTTP/1.1 $status $reason\r\nContent-Type: $type\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n".toByteArray())
        out.write(body)
        out.flush()
    }

    private fun localAddress(): String? = runCatching {
        NetworkInterface.getNetworkInterfaces().toList()
            .filter { it.isUp && !it.isLoopback }
            .flatMap { it.inetAddresses.toList() }
            .filterIsInstance<Inet4Address>()
            .firstOrNull { it.isSiteLocalAddress }
            ?.hostAddress
    }.getOrNull()

    companion object {
        const val PORT = 8687
        val KEY_FIELDS = setOf("tmdb", "omdb", "oskey", "osuser", "ospass", "github")
        private const val MAX_FORM = 20_000

        /** "a=1&b=two+words" → {a=1, b=two words}. */
        fun parseForm(body: String): Map<String, String> = body.split('&').mapNotNull { pair ->
            val key = pair.substringBefore('=', "").takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            runCatching { URLDecoder.decode(key, "UTF-8") to URLDecoder.decode(pair.substringAfter('=', ""), "UTF-8") }.getOrNull()
        }.toMap()

        private val PAGE = """
            <!doctype html><html><head><meta name="viewport" content="width=device-width, initial-scale=1">
            <title>Add a playlist to Skyfall</title>
            <style>
              body{font-family:system-ui,-apple-system,sans-serif;background:#061338;color:#eef3ff;margin:0;padding:24px;max-width:560px}
              h1{font-size:24px;margin:0 0 6px} p{color:#a9b7d6;line-height:1.5}
              label{display:block;margin:14px 0 6px;color:#a9b7d6;font-size:14px}
              input{width:100%;box-sizing:border-box;font-size:17px;padding:13px 14px;border-radius:12px;border:1px solid #2a4790;background:#0c2560;color:#eef3ff}
              .tabs{display:flex;gap:8px;margin:16px 0 4px} .tabs button{flex:1;padding:12px;border-radius:12px;border:1px solid #2a4790;background:#0c2560;color:#eef3ff;font-size:16px}
              .tabs button.on{background:#00beeb;color:#02121e;border-color:#00beeb;font-weight:600}
              .send{margin-top:20px;width:100%;background:#00beeb;color:#02121e;font-weight:600;font-size:17px;padding:15px;border:0;border-radius:12px}
              #result,#kresult{margin-top:16px;font-weight:600} .m3u{display:none}
              .bad{color:#ff8b8b} .ok{color:#7ee2a8} details{margin-top:28px;border-top:1px solid #2a4790;padding-top:18px} summary{font-size:19px;font-weight:600}
              small{color:#a9b7d6}
            </style></head><body>
            <h1>Set up Skyfall</h1>
            <p>Type the details from your provider. They go straight to the TV box on your Wi-Fi.</p>
            <div class="tabs"><button id="tx" class="on" type="button">Xtream Codes</button><button id="tm" type="button">M3U link</button></div>
            <form id="f">
              <input type="hidden" name="type" id="type" value="xtream">
              <label>Name (optional)</label><input name="name" autocomplete="off">
              <label class="xt">Server address</label><label class="m3u">Playlist link (M3U)</label>
              <input name="server" autocapitalize="off" autocomplete="off" inputmode="url" placeholder="http://">
              <div class="xt"><label>Username</label><input name="username" autocapitalize="off" autocomplete="off">
              <label>Password</label><input name="password" type="password" autocomplete="off"></div>
              <button class="send" type="submit">Send to the TV</button>
            </form>
            <div id="result"></div>
            <details id="keys"><summary>Keys for pictures, ratings and subtitles</summary>
            <p>All free, all optional. Fill in only the ones you have; the rest stay as they are.</p>
            <form id="k">
              <label>TMDB key <small>(posters and details: themoviedb.org, Settings, API)</small></label><input name="tmdb" autocapitalize="off" autocomplete="off">
              <label>OMDb key <small>(IMDb and Rotten Tomatoes scores: omdbapi.com)</small></label><input name="omdb" autocapitalize="off" autocomplete="off">
              <label>OpenSubtitles key <small>(opensubtitles.com, Consumers)</small></label><input name="oskey" autocapitalize="off" autocomplete="off">
              <label>OpenSubtitles username</label><input name="osuser" autocapitalize="off" autocomplete="off">
              <label>OpenSubtitles password</label><input name="ospass" type="password" autocomplete="off">
              <label>GitHub access token <small>(for updates)</small></label><input name="github" autocapitalize="off" autocomplete="off">
              <button class="send" type="submit">Send the keys to the TV</button>
            </form><div id="kresult"></div></details>
            <script>
              const show = m3u => {
                document.getElementById('type').value = m3u ? 'm3u' : 'xtream';
                document.getElementById('tx').className = m3u ? '' : 'on';
                document.getElementById('tm').className = m3u ? 'on' : '';
                document.querySelectorAll('.xt').forEach(e => e.style.display = m3u ? 'none' : 'block');
                document.querySelectorAll('.m3u').forEach(e => e.style.display = m3u ? 'block' : 'none');
              };
              document.getElementById('tx').onclick = () => show(false);
              document.getElementById('tm').onclick = () => show(true);
              document.getElementById('f').addEventListener('submit', async e => {
                e.preventDefault();
                const out = document.getElementById('result'); out.textContent = 'Sending…';
                try {
                  const r = await fetch('/CODE/add', {method:'POST', headers:{'Content-Type':'application/x-www-form-urlencoded'},
                    body: new URLSearchParams(new FormData(e.target)).toString()});
                  out.className = ''; out.textContent = await r.text();
                  if (out.textContent.startsWith('Sent')) follow(out);
                } catch (err) { out.textContent = 'Couldn’t reach the TV. Is the page with the code still open on it?'; }
              });
              // The TV's progress, here too: if a detail was wrong, it's put right in the form above and sent again.
              const follow = async out => {
                for (let i = 0; i < 400; i++) {
                  await new Promise(r => setTimeout(r, 1500));
                  let t = ''; try { t = await (await fetch('/CODE/progress')).text(); } catch (e) { out.className = 'ok'; out.textContent = 'All done: look at the TV.'; return; }
                  const [how, words] = [t.split('|')[0], t.split('|').slice(1).join('|')];
                  if (!words) continue;
                  out.className = how; out.textContent = words;
                  if (how !== 'busy') return;
                }
              };
              if (location.hash === '#keys') document.getElementById('keys').open = true;
              document.getElementById('k').addEventListener('submit', async e => {
                e.preventDefault();
                const out = document.getElementById('kresult'); out.textContent = 'Sending…';
                try {
                  const r = await fetch('/CODE/keys', {method:'POST', headers:{'Content-Type':'application/x-www-form-urlencoded'},
                    body: new URLSearchParams(new FormData(e.target)).toString()});
                  out.className = 'ok'; out.textContent = await r.text();
                } catch (err) { out.className = 'bad'; out.textContent = 'Couldn’t reach the TV. Is the page with the code still open on it?'; }
              });
            </script></body></html>
        """.trimIndent()
    }
}
