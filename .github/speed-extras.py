"""Helpers for the speed check with a big library (speed-library.sh).

  seed SEED_DB OUT_DIR   makes, from the big library:
      viewing_habits.xml, channel_check.xml, updates.xml   Skyfall's small settings files, as after months of use
      show.db                   the library again, with one long show added and its posters on this machine
      settings.preferences_pb   Films and Series showing the list of categories (Settings > Appearance)
  pictures PORT LOG      answers every request with a poster, noting each in LOG
  compare BEFORE AFTER   the numbers noted for each version ("name|value" lines), side by side
"""
import os
import random
import shutil
import sqlite3
import struct
import sys
import time
import zlib
from xml.sax.saxutils import escape, quoteattr

PICTURES = "http://127.0.0.1:8099/"
SEASONS, EPISODES = 25, 12
BIG = 8000


def xml(path, body):
    with open(path, "w", encoding="utf-8") as f:
        f.write("<?xml version='1.0' encoding='utf-8' standalone='yes' ?>\n<map>\n" + body + "\n</map>\n")


def add(db, table, row):
    names = ",".join(f'"{n}"' for n in row)
    db.execute(f"INSERT INTO {table} ({names}) VALUES ({','.join('?' * len(row))})", list(row.values()))


def one(db, query):
    db.row_factory = sqlite3.Row
    row = db.execute(query).fetchone()
    db.row_factory = None
    return dict(row)


def seed(source, out):
    os.makedirs(out, exist_ok=True)
    # The build number is another workflow's, so Skyfall may think an update is waiting and offer it over the
    # screen being timed. It believes it has just checked, so neither version asks.
    xml(f"{out}/updates.xml", '    <long name="last_check" value="4102444800000" />')
    # Films and Series as the list of categories: one Down is then one category opened.
    entry = b"\x0a\x0clibrary_view" + b"\x12\x02\x08\x00"
    with open(f"{out}/settings.preferences_pb", "wb") as f:
        f.write(b"\x0a" + bytes([len(entry)]) + entry)
        theme = os.environ.get("THEME", "").encode()
        if theme:
            entry = b"\x0a\x05theme" + b"\x12" + bytes([len(theme) + 2]) + b"\x2a" + bytes([len(theme)]) + theme
            f.write(b"\x0a" + bytes([len(entry)]) + entry)

    db = sqlite3.connect(source)
    keys = [f"{p}|{k}" for p, k in db.execute(
        "SELECT playlistId, variantKey FROM channels WHERE kind = 'live' GROUP BY playlistId, variantKey ORDER BY MIN(id)")]
    db.close()
    rng = random.Random(11)
    # 150 channels watched. The same eight come out top at any hour, or a run that passed the hour would show
    # the two versions different Homes.
    rows = []
    for i, key in enumerate(keys[3::7][:150]):
        marks = [5 + i] * 168 if i < 8 else [int(rng.random() < 0.3) for _ in range(168)]
        rows.append(f"    <string name={quoteattr(key)}>{','.join(map(str, marks))}</string>")
    xml(f"{out}/viewing_habits.xml", "\n".join(rows))
    dead = "\n".join(f"        <string>{escape(k)}</string>" for k in keys[5::20][:400])
    xml(f"{out}/channel_check.xml", f'    <set name="dead">\n{dead}\n    </set>')

    shutil.copyfile(source, f"{out}/show.db")
    db = sqlite3.connect(f"{out}/show.db")
    db.execute("UPDATE channels SET logo = replace(logo, 'http://img.invalid/', ?) WHERE kind IN ('movie', 'series')", (PICTURES,))
    # An M3U playlist lists every episode, so its page is filled from the database and asks no server.
    # Numbered -1, which puts its category first in the list.
    playlist = one(db, "SELECT * FROM playlists ORDER BY id LIMIT 1")
    playlist.update(id=-1, name="Shows", type="m3u", address="http://shows.invalid/list.m3u", username=None, password=None,
                    guideUrls="", addedAt=playlist["addedAt"] + 1)
    add(db, "playlists", playlist)
    episode = one(db, "SELECT * FROM channels WHERE kind = 'series' LIMIT 1")
    del episode["id"]
    position = 0
    for s in range(1, SEASONS + 1):
        for e in range(1, EPISODES + 1):
            name = f"Long Running Show S{s:02d} E{e:02d} The Story of {s * 100 + e}"
            episode.update(playlistId=-1, name=name, baseName=name, variantKey=name.lower(), remoteId=None, logo=PICTURES + "show.png",
                           url=f"http://shows.invalid/{s}x{e}.mkv", groupName="A long show", position=position)
            add(db, "channels", episode)
            position += 1
    db.commit()
    db.close()

    # And with four very long categories of films, first in the list, each with posters of its own.
    shutil.copyfile(f"{out}/show.db", f"{out}/big.db")
    db = sqlite3.connect(f"{out}/big.db")
    film = one(db, "SELECT * FROM channels WHERE kind = 'movie' LIMIT 1")
    del film["id"]
    for c in range(1, 5):
        for i in range(BIG):
            name = [f"EN - Silver Road {c} {i} (2019) [4K]", f"Silver Road {c} {i - 1} (2019) FHD", f"FR - Night River {c} {i} (2021)",
                    f"Garden Story {c} {i}"][i % 4]
            film.update(playlistId=-1, name=name, baseName=name, variantKey=name.lower(), remoteId=None, logo=f"{PICTURES}big{c}-{i}.png",
                        url=f"http://shows.invalid/movie/some.user/some.password/{c}{i:05d}.mkv", groupName=f"Everything {c}", position=position)
            add(db, "channels", film)
            position += 1
    db.commit()
    db.close()
    print(f"extras: {len(rows)} channels with viewing habits, {len(keys[5::20][:400])} marked not working, "
          f"a show with {SEASONS} seasons of {EPISODES}")


def poster(n, w=342, h=513):
    """A made-up poster, in one of a few colours, detailed enough to take unpacking."""
    rng = random.Random(n)
    tint = [rng.randrange(40, 200) for _ in range(3)]
    noise = rng.randbytes(w * 3)
    raw = bytearray()
    for y in range(h):
        raw.append(0)
        shift = (y * 7 * 3) % (w * 3)
        line = noise[shift:] + noise[:shift]
        raw += bytes((tint[x % 3] * (h - y) // h + (line[x] >> 3)) & 255 for x in range(w * 3))

    def part(kind, data):
        return struct.pack(">I", len(data)) + kind + data + struct.pack(">I", zlib.crc32(kind + data))
    return (b"\x89PNG\r\n\x1a\n" + part(b"IHDR", struct.pack(">IIBBBBB", w, h, 8, 2, 0, 0, 0))
            + part(b"IDAT", zlib.compress(bytes(raw), 6)) + part(b"IEND", b""))


def pictures(port, log):
    from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
    made = [poster(n) for n in range(12)]

    class Answer(BaseHTTPRequestHandler):
        protocol_version = "HTTP/1.1"

        def do_GET(self):
            data = made[zlib.crc32(self.path.encode()) % len(made)]
            self.send_response(200)
            self.send_header("Content-Type", "image/png")
            self.send_header("Content-Length", str(len(data)))
            self.end_headers()
            self.wfile.write(data)
            with open(log, "a") as f:
                f.write(f"{self.path} {time.time_ns() // 1000000}\n")

        def log_message(self, *args):
            pass

    ThreadingHTTPServer(("127.0.0.1", int(port)), Answer).serve_forever()


def read(path):
    found = {}
    if os.path.exists(path):
        for line in open(path, encoding="utf-8", errors="replace"):
            name, _, value = line.strip().rpartition("|")
            try:
                found.setdefault(name, []).append(float(value))
            except ValueError:
                pass
    return found


def compare(before, after):
    a, b = read(before), read(after)

    def middle(v):
        v = sorted(v)
        return (v[(len(v) - 1) // 2] + v[len(v) // 2]) / 2

    def show(v):
        return f"{middle(v):g} ({' '.join(f'{x:g}' for x in v)})" if v else "-"

    print(f"{'compare':<58} {'before (each go)':<34} {'after (each go)':<34} change")
    for name in list(dict.fromkeys([*a, *b])):
        x, y = a.get(name, []), b.get(name, [])
        said = "only one version measured"
        if x and y:
            was, now = middle(x), middle(y)
            said = f"{(now - was) * 100 / was:+.0f}%" if was else f"{now - was:+g}"
            # Every go of one version on the same side of every go of the other, or it could be chance.
            if len(x) < 2 or len(y) < 2:
                said += "  (one go only)"
            elif not (max(x) < min(y) or max(y) < min(x)):
                said += "  (goes overlap: no clear difference)"
        print(f"{name:<58} {show(x):<34} {show(y):<34} {said}")


if __name__ == "__main__":
    {"seed": seed, "pictures": pictures, "compare": compare}[sys.argv[1]](*sys.argv[2:])
