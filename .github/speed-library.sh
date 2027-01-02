#!/usr/bin/env bash
# With a big library already saved: start-up until Home has settled, and screens opening and moving, for the
# version published now ("before") and this branch ("after"), taking turns. Then the extras, below: coming back
# to Skyfall, memory, the guide, the menu and a long show's page, with the numbers side by side at the end.
set -u
PKG=app.tvplayer
ACT=app.tvplayer/.MainActivity
ROUNDS=${ROUNDS:-2}
# A round's extras are cut down if they'd take the whole past this many seconds (for both versions alike).
LIMIT=${LIMIT:-2300}
DATA=/data/data/$PKG
# (Nothing asked of the emulator can hold everything else up.)
adb() { timeout -k 5 180 adb "$@"; }
repeat_key() { local all=""; for i in $(seq 1 "$2"); do all="$all $1"; done; adb shell input keyevent $all; }
median() { grep -E '^[0-9]+$' | sort -n | awk '{a[NR]=$1} END {if (NR) print a[int((NR+1)/2)]; else print "-"}'; }
curl -sL -o before.apk https://github.com/EquitosFX/northlight/releases/latest/download/northlight.apk
cp app/build/outputs/apk/release/app-release.apk after.apk
adb wait-for-device
adb root; sleep 3; adb wait-for-device
adb shell setprop dalvik.vm.dex2oat-minidebuginfo true
adb push seed.db /data/local/tmp/seed.db >/dev/null
rm -rf lib.* extras
# (Kept away from this shell's own jobs: "wait", further down, would wait for it for ever.)
case "${ONLY:-}" in
  festive) export THEME=christmas; ONLY=moving;;
  festive-layers) export THEME=christmas; ONLY=layers;;
  festive-library) export THEME=christmas; ONLY=library;;
esac
if [ -n "${THEME:-}" ]; then
  # Says it has little memory, so Skyfall takes it for one of the less powerful boxes. (Android has to start again to notice.)
  adb shell "setenforce 0; setprop ro.config.low_ram true; stop; sleep 3; setprop sys.boot_completed 0; start"
  for i in $(seq 60); do [ "$(adb shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" = 1 ] && break; sleep 2; done
  sleep 15; adb shell input keyevent 82; echo "little memory: $(adb shell getprop ro.config.low_ram)"
fi
python3 .github/speed-extras.py seed seed.db extras && for f in extras/*; do adb push "$f" /data/local/tmp/ >/dev/null; done
( python3 .github/speed-extras.py pictures 8099 lib.pictures >/dev/null 2>&1 & echo $! > pictures.pid )
adb reverse tcp:8099 tcp:8099 >/dev/null
adb push .github/speed-keys.sh /data/local/tmp/speed-keys.sh >/dev/null
# Compiled from its startup profile, as the in-app updater has Android do on the TV boxes. (The profile has to
# be put in place first: asking for the compiling alone finds none, and Skyfall then runs interpreted.)
compiled() {
  adb shell am broadcast -a androidx.profileinstaller.action.INSTALL_PROFILE $PKG/androidx.profileinstaller.ProfileInstallReceiver >/dev/null
  sleep 2
  adb shell am force-stop $PKG
  adb shell cmd package compile -f -m speed-profile $PKG >/dev/null 2>&1
  echo "$variant: $(adb shell dumpsys package dexopt | tr -d '\r' | grep -A3 "\[$PKG\]" | grep status | tr -s ' '), compiled code $(adb shell "du -k \$(dirname \$(pm path $PKG | head -1 | cut -d: -f2))/oat/*/base.odex" | cut -f1) KB"
}
# One of Skyfall's own files put in its place: from (in /data/local/tmp), to (in Skyfall's folder). Skyfall must be closed.
give() {
  adb shell "[ -f /data/local/tmp/$1 ] && { d=\$(dirname $DATA/$2); own=\$(stat -c %U:%G $DATA/files); mkdir -p \$d; cp /data/local/tmp/$1 $DATA/$2; chown \$own \$d $DATA/$2; chmod 771 \$d; chmod 660 $DATA/$2; restorecon -R \$d; }"
}
put_library() {
  adb shell am start -W -n $ACT >/dev/null; sleep 4
  adb shell am force-stop $PKG; sleep 1
  adb shell "rm -f $DATA/databases/northlight.db*; cp /data/local/tmp/seed.db $DATA/databases/northlight.db; chown \$(stat -c %U:%G $DATA/files) $DATA/databases/northlight.db; restorecon -R $DATA/databases"
  # As after months of use: channels usually watched, and channels that failed their last check.
  for f in viewing_habits channel_check updates; do give $f.xml shared_prefs/$f.xml; done
  adb shell am start -W -n $ACT >/dev/null; sleep 35
  # Leaving it, as a person does (Home is kept for next time).
  adb shell input keyevent 3; sleep 4
}
frames() { adb shell dumpsys gfxinfo $PKG | tr -d '\r' | grep -E "Total frames rendered|Janky frames|50th percentile|90th percentile|95th percentile|99th percentile" | sed 's/.*: //' | tr '\n' ' '; echo; }
measure() {
  variant=$1
  adb uninstall $PKG >/dev/null 2>&1
  adb install -r "$variant.apk" >/dev/null || { echo "$variant: install failed"; return; }
  compiled
  put_library
  [ "${2:-}" = settling ] && return
  adb logcat -c
  for i in $(seq 1 5); do
    adb shell am force-stop $PKG; sleep 2
    t=$(adb shell am start -W -n $ACT | tr -d '\r' | awk -F': ' '/TotalTime/ {print $2}')
    [ "$i" -gt 1 ] && echo "$t" >> "lib.starts.$variant"
    sleep 1
    # Processor time so far, in ms: the screen's own thread, how long it waited its turn, drawing, everything else.
    # (Far steadier than the times themselves, which are mostly the emulator's own drawing.)
    adb shell "p=\$(pidof $PKG); cd /proc/\$p/task; for t in *; do echo \$t \$(cat \$t/schedstat) \$(cat \$t/comm); done; echo pid \$p" 2>/dev/null | tr -d '\r' | awk '
      $1=="pid" {pid=$2} $1!="pid" {run[$1]=$2/1e6; wait[$1]=$3/1e6; name[$1]=$5}
      END {for (t in run) {if (t==pid) {m=run[t]; w=wait[t]} else if (name[t]=="RenderThread") r+=run[t]; else o+=run[t]} printf "%d %d %d %d\n", m, w, r, o}' >> "lib.cpu.$variant"
    sleep 4
    adb shell input keyevent 3; sleep 3
  done
  # Filmed starting, to see when the screen stops changing.
  for i in 1 2 3; do
    adb shell am force-stop $PKG; sleep 2
    adb shell "screenrecord --size 640x360 --time-limit 7 /data/local/tmp/s.mp4" & 
    sleep 1; adb shell am start -n $ACT >/dev/null; wait
    adb pull /data/local/tmp/s.mp4 s.mp4 >/dev/null 2>&1
    python3 .github/settled.py s.mp4 | sed "s/^/$variant: filmed: /"
    adb shell input keyevent 3; sleep 3
  done
  journey() {
    local name=$1; shift
    adb shell am force-stop $PKG; sleep 2
    adb shell am start -W -n $ACT >/dev/null; sleep 6
    adb shell dumpsys gfxinfo $PKG reset >/dev/null
    "$@"
    sleep 1
    echo "$variant: $name: $(frames)"
  }
  guide() { repeat_key 20 1; sleep 3; repeat_key 22 1; repeat_key 23 1; sleep 2; repeat_key 20 30; repeat_key 22 8; repeat_key 21 8; repeat_key 19 15; }
  films() { repeat_key 20 3; sleep 4; repeat_key 22 1; sleep 1; repeat_key 22 1; repeat_key 20 25; repeat_key 22 6; repeat_key 19 10; }
  series() { repeat_key 20 4; sleep 4; repeat_key 22 1; sleep 1; repeat_key 22 1; repeat_key 20 15; repeat_key 23 1; sleep 3; repeat_key 4 1; }
  home() { repeat_key 22 1; repeat_key 20 6; repeat_key 22 6; repeat_key 19 6; }
  menu() { repeat_key 20 10; repeat_key 19 10; }
  journey "Home" home
  journey "Menu" menu
  journey "TV guide" guide
  journey "Films" films
  journey "Series" series
  adb logcat -d -s SkyfallTiming | tr -d '\r' >> "lib.timings.$variant"
  if adb logcat -d | grep -q "FATAL EXCEPTION"; then
    echo "$variant: CRASHED"; adb logcat -d | grep -A25 "FATAL EXCEPTION" | head -50
  fi
}
# A number noted for the table at the end.
rec() { case $2 in ''|*[!0-9.]*) ;; *) echo "$1|$2" >> "lib.numbers.$variant";; esac; }
# The keyboard inside the emulator that takes our presses, if there is one: "-" if not.
find_keys() {
  KEYS=-
  local d
  for d in $(adb shell getevent -lp 2>/dev/null | tr -d '\r' | awk '
      function done_with() { if (dev != "" && down && up && left && right) print dev }
      /^add device/ {done_with(); dev=$NF; down=up=left=right=0}
      {for (i=1; i<=NF; i++) {if ($i=="KEY_DOWN") down=1; if ($i=="KEY_UP") up=1; if ($i=="KEY_LEFT") left=1; if ($i=="KEY_RIGHT") right=1}}
      END {done_with()}'); do
    adb shell sh /data/local/tmp/speed-keys.sh "$d" tap 20 1 100 >/dev/null
    # (Its number on the keyboard, 108, shows only on a press that came this way.)
    if adb shell dumpsys input | grep -q "scanCode=108"; then KEYS=$d; break; fi
  done
  echo "extras: buttons are pressed through ${KEYS/#-/input keyevent (slower, and never held)}"
}
keys() { adb shell sh /data/local/tmp/speed-keys.sh "$KEYS" "$@" | tr -d '\r' | sed "s/^/$variant: /"; }
in_front() { adb shell dumpsys activity activities | grep -E "mResumedActivity|topResumedActivity" | grep -q "$PKG/"; }
# The processor time the screen's own thread has used so far, in ms.
thread_ms() { adb shell "cat /proc/\$(pidof $PKG)/schedstat" 2>/dev/null | awk 'NR==1 {printf "%d", $1/1e6}'; }
# Does something and says how smoothly the screen moved meanwhile: name, then what to do.
moving() {
  local name=$1 from to all; shift
  adb shell dumpsys gfxinfo $PKG reset >/dev/null
  from=$(thread_ms)
  "$@"
  sleep 1
  to=$(thread_ms); all=$(frames)
  if ! in_front || [ -z "$from" ] || [ -z "$to" ]; then echo "$variant: $name: not measured (Skyfall wasn't on screen)"; return 1; fi
  echo "$variant: $name: frames, late, 50/90/95/99th: $all screen's own thread $((to - from)) ms"
  set -- $all
  rec "$name: frames drawn" "${1:-}"
  rec "$name: late frames, %" "$(echo "${3:-}" | tr -d '()%')"
  rec "$name: 95% of frames within, ms" "$(echo "${6:-}" | tr -d 'ms')"
  rec "$name: screen's own thread, ms" "$((to - from))"
}
# Memory in MB, after having Skyfall clear up what it has finished with (or it's mostly chance).
memory() {
  local now
  adb shell "kill -10 \$(pidof $PKG)" >/dev/null 2>&1; sleep 3
  now=$(adb shell dumpsys meminfo $PKG | tr -d '\r' | awk '
    /TOTAL PSS:/ && !t {t=$3} /^ *TOTAL:/ && !t {t=$2} /Java Heap:/ && !j {j=$3} /Native Heap:/ && !n {n=$3}
    END {if (t) printf "%d %d %d", t/1024, j/1024, n/1024}')
  if [ -z "$now" ]; then echo "$variant: memory $1: not measured (Skyfall isn't running)"; return; fi
  set -- "$1" $now
  echo "$variant: memory $1: $2 MB in all, Java heap $3 MB, native heap $4 MB"
  rec "memory $1: in all, MB" "$2"; rec "memory $1: Java heap, MB" "$3"; rec "memory $1: native heap, MB" "$4"
}
open_fresh() { adb shell am force-stop $PKG; sleep 2; adb shell am start -W -n $ACT >/dev/null; sleep "$1"; }
# Leaves by the Home button and comes back some seconds later; moves down the menu straight away.
come_back() {
  local name=$1 t
  adb shell input keyevent 3; sleep "$2"
  [ -n "${3:-}" ] && memory "$3"
  if ! adb shell pidof $PKG >/dev/null; then echo "$variant: $name: Android had closed Skyfall"; fi
  returning() {
    t=$(adb shell am start -W -n $ACT | tr -d '\r' | awk -F': ' '/^TotalTime/ {t=$2} /^WaitTime/ {w=$2} END {print t ? t : w}')
    keys tap 20 5 150 >/dev/null
  }
  moving "$name, then 5 down the menu" returning
  echo "$variant: $name: ${t:-?} ms"; rec "$name, ms" "${t:-}"
  keys tap 19 5 150 >/dev/null; sleep 2
}
crashed() {
  if adb logcat -d | grep -q "FATAL EXCEPTION"; then
    echo "$variant: CRASHED in the extras"; adb logcat -d | grep -A25 "FATAL EXCEPTION" | head -50
  fi
}
# What the original measurements leave out. The same presses for both versions; whatever one of them lacks, or
# fails at, is said and passed over. First: coming back, the menu, the guide.
extras() {
  variant=$1
  adb logcat -c
  # Coming back, and the menu one press at a time.
  open_fresh 8
  for i in 1 2 3; do come_back "coming back after 6 s" 6; done
  sleep 2
  moving "menu, 10 down 150 ms apart" keys tap 20 10 150
  moving "menu, 10 up 150 ms apart" keys tap 19 10 150
  # The guide: into All channels. (On from Home, where that left it.)
  sleep 1
  repeat_key 20 1; sleep 3; repeat_key 22 1; repeat_key 23 1; sleep 3
  moving "guide, 30 down one at a time" keys tap 20 30 300
  sleep 2
  moving "guide, down held 5 s" keys hold 20 5
  sleep 2
  moving "guide, 8 right" keys tap 22 8 400
  moving "guide, 8 left" keys tap 21 8 400
  adb logcat -d -s SkyfallTiming | tr -d '\r' | grep -o "TV guide moving: .*" | sed "s/^/$variant: guide, Skyfall's own count: /"
  crashed
}
# Second: memory, a tour of the categories, and a long show's page.
extras_library() {
  variant=$1
  adb logcat -c
  # The library with posters to fetch, a long show, and Films and Series as lists of categories.
  adb shell am force-stop $PKG; sleep 1
  adb shell "rm -f $DATA/databases/northlight.db*"
  give show.db databases/northlight.db
  give settings.preferences_pb files/datastore/settings.preferences_pb
  : > lib.pictures
  open_fresh 22
  memory "after opening"
  # Twelve categories of Films, then of Series, each looked at for just over a second.
  tour() {
    repeat_key 20 3; sleep 4; repeat_key 22 1; sleep 1; keys tap 20 12 1200
    repeat_key 4 1; sleep 1; repeat_key 20 1; sleep 4; repeat_key 22 1; sleep 1; keys tap 20 12 1200
  }
  moving "tour of 12 categories in Films and in Series" tour
  echo "$variant: tour: $(wc -l < lib.pictures) posters fetched"; rec "tour: posters fetched" "$(wc -l < lib.pictures | tr -d ' ')"
  memory "after the tour"
  repeat_key 4 1
  come_back "coming back after 30 s, following the tour" 30 "after the tour, in the background"
  # The long show: first category in Series, its only poster.
  open_fresh 8
  repeat_key 20 4; sleep 4; repeat_key 22 1; sleep 2; repeat_key 22 1; sleep 2
  open_show() { repeat_key 23 1; sleep 4; }
  moving "25-season show, opening its page" open_show
  local t=$(adb logcat -d -s SkyfallTiming | tr -d '\r' | sed -n 's/.*Series page \([0-9]*\) ms.*/\1/p' | tail -1)
  if [ -n "$t" ]; then
    echo "$variant: 25-season show: page ready in $t ms"; rec "25-season show, page ready, ms" "$t"
    repeat_key 20 1; sleep 2
    moving "25-season show, 9 along the episodes" keys tap 22 9 300
    moving "25-season show, 24 down the seasons" keys tap 20 24 300
  else
    echo "$variant: 25-season show: its page didn't open, so not measured"
  fi
  # A picture of where that ended, to check by eye.
  adb exec-out screencap -p > "lib.screen.$variant.png"
  # Everything as it was.
  adb shell am force-stop $PKG; sleep 1
  adb shell "rm -f $DATA/files/datastore/settings.preferences_pb $DATA/databases/northlight.db*"
  give seed.db databases/northlight.db
  crashed
}
# Third: categories of 8,000 films opened for the first time: from the press to their first poster being asked for.
extras_big() {
  variant=$1
  adb logcat -c
  adb shell am force-stop $PKG; sleep 1
  adb shell "rm -f $DATA/databases/northlight.db*"
  give big.db databases/northlight.db
  give settings.preferences_pb files/datastore/settings.preferences_pb
  # (Once to get everything ready in the background, which is done after a playlist's been downloaded.)
  open_fresh 60
  memory "with 32,000 more films"
  for go in 1 2; do
    # (Posters fetched afresh each time. The first long category is the one Films opens on.)
    adb shell "rm -rf $DATA/cache/image_cache $DATA/cache/poster-copies"
    open_fresh 9
    repeat_key 20 3; sleep 4; repeat_key 22 1; sleep 1
    for c in 2 3 4; do
      : > lib.pictures
      local from=$(date +%s%3N) ms
      keys tap 20 1 100 >/dev/null; sleep 3
      ms=$(grep "/big$c-" lib.pictures | head -1 | awk -v f="$from" '{print $2 - f}')
      echo "$variant: category of 8,000 films, first poster after ${ms:-?} ms"; rec "category of 8,000 films, press to first poster, ms" "${ms:-}"
      ms=$(grep "/big$c-" lib.pictures | sed -n 6p | awk -v f="$from" '{print $2 - f}')
      rec "category of 8,000 films, press to sixth poster, ms" "${ms:-}"
    done
  done
  adb logcat -d -s SkyfallTiming | tr -d '\r' | grep -oE "(Categories made ready|Category|Names for searching|Versions gathered: [0-9]{4}).*" | sort | uniq -c | sort -rn | head -20 | sed "s/^/$variant: big: /"
  adb shell am force-stop $PKG; sleep 1
  adb shell "rm -f $DATA/files/datastore/settings.preferences_pb $DATA/databases/northlight.db*"
  give seed.db databases/northlight.db
  crashed
}
# ONLY=moving: the processor time each kind of press costs, screen by screen (what a slow box feels), and what
# the screen's own thread spends it on. The emulator draws without a graphics chip, so its frames say little.
rthread_ms() { adb shell "p=\$(pidof $PKG); for t in /proc/\$p/task/*; do [ \"\$(cat \$t/comm)\" = RenderThread ] && cat \$t/schedstat; done" 2>/dev/null | tr -d '\r' | awk '{s+=$1} END {printf "%d", s/1e6}'; }
# What drawing costs without a graphics chip: the emulator paints every pixel on the server's processor, outside the
# "TV box" itself, on a thread of its own. More painted over more = more of this.
chip_ms() {
  local p=$(pgrep -f 'qemu-system' | head -1) t c
  for t in /proc/$p/task/*; do
    c=$(cat $t/comm 2>/dev/null); [ "$c" = RenderThread ] && echo "$(cut -d' ' -f1 $t/schedstat 2>/dev/null) $c"
  done | awk '{s+=$1} END {printf "%d", s/1e6}'
}
chip_threads() {
  local p=$(pgrep -f 'qemu-system' | head -1) t
  for t in /proc/$p/task/*; do echo "$(cut -d' ' -f1 $t/schedstat) $(cat $t/comm)"; done | awk '{n=$1; $1=""; s[$0]+=n} END {for (k in s) printf "%8d ms %s\n", s[k]/1e6, k}' | sort -rn | head -14
}
costs() {
  local name=$1 presses=$2 m r m2 r2 c c2; shift 2
  adb shell dumpsys gfxinfo $PKG reset >/dev/null
  m=$(thread_ms); r=$(rthread_ms); c=$(chip_ms)
  "$@"; sleep 1.5
  m2=$(thread_ms); r2=$(rthread_ms); c2=$(chip_ms)
  if ! in_front; then echo "$variant: $name: Skyfall wasn't on screen"; return; fi
  echo "$variant: $name: screen's thread $((m2 - m)) ms, drawing thread $((r2 - r)) ms for $presses presses; frames $(frames)"
  rec "$name: screen's thread, ms" $((m2 - m)); rec "$name: drawing thread, ms" $((r2 - r)); rec "$name: painting, ms" $((c2 - c))
}
spent_on() {
  local name=$1; shift
  adb shell "simpleperf record -p \$(pidof $PKG) -e cpu-clock -f 2000 -g --duration 6 -o /data/local/tmp/p.data" >/dev/null 2>&1 &
  local job=$!
  sleep 1; "$@"; wait $job
  local main=$(adb shell pidof $PKG | tr -d '\r')
  echo "=== $variant: $name: by thread"; adb shell "simpleperf report -i /data/local/tmp/p.data --sort comm" 2>/dev/null | head -22
  echo "=== $variant: $name: the screen's thread, with what it called"
  adb shell "simpleperf report -i /data/local/tmp/p.data --tids $main --children --sort symbol" 2>/dev/null | grep -v "^$" | head -170 | cut -c1-210
}
extras_moving() {
  variant=$1
  adb logcat -c
  adb shell am force-stop $PKG; sleep 1
  adb shell "rm -f $DATA/databases/northlight.db*"
  give big.db databases/northlight.db
  give settings.preferences_pb files/datastore/settings.preferences_pb
  open_fresh ${SETTLE:-45}
  for go in 1 2 3; do
    open_fresh 9
    # Home: down its rows and along them.
    repeat_key 22 1; sleep 1
    costs "Home, 5 down" 5 keys tap 20 5 400
    costs "Home, 8 along" 8 keys tap 22 8 300
    open_fresh 6
    # Films, a long category: down its posters singly, held, and back up; and along.
    repeat_key 20 3; sleep 4; repeat_key 22 1; sleep 1; keys tap 20 1 100 >/dev/null; sleep 3
    costs "categories, 10 down quickly" 10 keys tap 20 10 150
    keys tap 19 10 150 >/dev/null; sleep 3
    repeat_key 22 1; sleep 2
    costs "posters, 20 down one at a time" 20 keys tap 20 20 350
    costs "posters, 20 back up" 20 keys tap 19 20 350
    costs "posters, 12 along and back" 12 zigzag
    costs "posters, down held 4 s" 80 keys hold 20 4
    costs "posters, up held 3 s" 60 keys hold 19 3
    if [ $go -eq 3 ]; then
      sleep 1; spent_on "posters, one at a time" keys tap 20 14 350
      sleep 1; spent_on "posters, held" keys hold 20 4
    fi
    # The guide.
    open_fresh 6
    repeat_key 20 1; sleep 3; keys tap 20 1 100 >/dev/null; sleep 1; repeat_key 22 1; repeat_key 23 1; sleep 3
    costs "guide, 15 down" 15 keys tap 20 15 350
    costs "guide, down held 4 s" 80 keys hold 20 4
    [ $go -eq 3 ] && { sleep 1; spent_on "guide, one at a time" keys tap 20 14 350; }
  done
  adb exec-out screencap -p > "lib.screen.$variant.png"
  echo "$variant: the emulator's own threads:"; chip_threads
  crashed
}
zigzag() { for i in 1 2 3; do keys tap 22 2 300 >/dev/null; keys tap 21 2 300 >/dev/null; done; }
# Where the processor's time goes in the first few seconds.
where() {
  variant=$1
  adb shell am force-stop $PKG; sleep 2
  adb shell "simpleperf record -a -e cpu-clock -f 1000 -g --duration 4 -o /data/local/tmp/p.data" >/dev/null 2>&1 &
  sleep 0.7; adb shell am start -n $ACT >/dev/null; wait
  echo "=== $variant: processor time by thread"
  adb shell "simpleperf report -i /data/local/tmp/p.data --sort comm,tid" 2>/dev/null | head -45
  main=$(adb shell pidof $PKG | tr -d '\r')
  echo "=== $variant: the main thread ($main), with what it called"
  adb shell "simpleperf report -i /data/local/tmp/p.data --tids $main --children --sort symbol" 2>/dev/null | head -150 | cut -c1-230
  adb shell input keyevent 3; sleep 3
}
# What Android saw used: starting up, and moving about (for the startup profile kept with the app).
used() {
  # (Run as it comes, not compiled ahead, or most of what's used isn't noted.)
  adb shell cmd package compile --reset $PKG; adb shell cmd package compile -f -m verify $PKG
  adb shell "rm -f /data/misc/profiles/cur/0/$PKG/primary.prof /data/misc/profiles/ref/$PKG/primary.prof; install -o \$(stat -c %u $DATA) -g \$(stat -c %u $DATA) -m 600 /dev/null /data/misc/profiles/cur/0/$PKG/primary.prof"
  for again in 1 2 3; do adb shell am force-stop $PKG; sleep 1; adb shell am start -W -n $ACT >/dev/null; sleep 7; done
  for k in 22 20 20 22 22 19 4 20 22 23 20 20 20 22 22 21 21 19 4 4 20 20 22 20 22 22 20 23 4 4 20 22 20 22 23 4 4 4 20 20 20 22 4 20 22 4 20 22 4 20 22 20 23 4 4; do adb shell input keyevent $k; sleep 0.5; done
  sleep 3
  adb shell "am broadcast -a androidx.profileinstaller.action.SAVE_PROFILE $PKG/androidx.profileinstaller.ProfileInstallReceiver"; sleep 5
  local apk=$(adb shell pm path $PKG | head -1 | cut -d: -f2 | tr -d '\r')
  adb shell "cp /data/misc/profiles/cur/0/$PKG/primary.prof /data/local/tmp/u.prof; cp $apk /data/local/tmp/u.apk; profman --dump-classes-and-methods --profile-file=/data/local/tmp/u.prof --apk=/data/local/tmp/u.apk --dex-location=$apk > /data/local/tmp/used.txt; wc -l /data/local/tmp/used.txt"
  adb pull /data/local/tmp/used.txt used.txt >/dev/null
  # (Packed small enough for the log: base64 -d | gunzip.)
  echo "=== used begins"; gzip -9 < used.txt | base64 -w 200; echo "=== used ends"
}
# The results so far, however the measuring ended.
finish() {
  trap - TERM
  for variant in before after; do
    echo "$variant: cold starts (ms): $(sort -n "lib.starts.$variant" | tr '\n' ' ') median $(median < "lib.starts.$variant")"
    for c in 1 2 3 4; do echo "$variant: opening, $(echo "main-thread waiting drawing everything-else" | cut -d' ' -f$c) ms: median $(cut -d' ' -f$c "lib.cpu.$variant" | median) of $(cut -d' ' -f$c "lib.cpu.$variant" | sort -n | tr '\n' ' ')"; done
    for name in "Start-up" "TV guide" "Films" "Series"; do
      echo "$variant: $name: $(sed -n "s/.*SkyfallTiming: $name \([0-9]*\) ms.*/\1/p" "lib.timings.$variant" | tr '\n' ' ') median $(sed -n "s/.*SkyfallTiming: $name \([0-9]*\) ms.*/\1/p" "lib.timings.$variant" | median)"
    done
    grep -o "SkyfallTiming: .*: .*" "lib.timings.$variant" | sort | uniq -c | sort -rn | head -40 | sed "s/^/$variant: /"
  done
  python3 .github/speed-extras.py compare lib.numbers.before lib.numbers.after
  kill "$(cat pictures.pid)" 2>/dev/null
  echo "=== finished after $((SECONDS / 60)) minutes"
}
# (To the log itself: the first go, below, is silent.)
exec 3>&1
trap 'exec >&3; echo "=== out of time: what was measured"; finish; exit 0' TERM
find_keys
# (A first go to settle the emulator down, not counted.)
measure before settling >/dev/null
echo "sizes: before $(du -k before.apk | cut -f1) KB, after $(du -k after.apk | cut -f1) KB; before is Skyfall $(adb shell dumpsys package $PKG | tr -d '\r' | sed -n 's/.*versionName=//p' | head -1)"
rm -f lib.starts.* lib.cpu.* lib.timings.*
# ONLY=layers: how many times over each dot of the main screens is painted (the work a slow graphics chip feels most).
layers() {
  local name=$1
  adb exec-out screencap -p > plain.png
  cp plain.png "plain.$variant.${name//[^A-Za-z]/}.png"
  adb shell "setprop debug.hwui.overdraw show; service call activity 1599295570" >/dev/null; sleep 2
  adb exec-out screencap -p > tinted.png
  adb shell "setprop debug.hwui.overdraw false; service call activity 1599295570" >/dev/null; sleep 1
  echo "$variant: painted over: $name: $(python3 .github/speed-layers.py plain.png tinted.png)"
}
if [ "${ONLY:-}" = layers ]; then
  python3 -c "import numpy, PIL" 2>/dev/null || pip install -q numpy pillow
  for v in before after; do
    variant=$v; adb uninstall $PKG >/dev/null 2>&1; adb install -r "$v.apk" >/dev/null; compiled
    adb shell am start -W -n $ACT >/dev/null; sleep 4
    adb shell am force-stop $PKG; sleep 1
    adb shell "rm -f $DATA/databases/northlight.db*"
    give big.db databases/northlight.db
    give settings.preferences_pb files/datastore/settings.preferences_pb
    give updates.xml shared_prefs/updates.xml
    open_fresh 45
    layers "Home, the menu open"
    repeat_key 22 1; sleep 2; keys tap 20 3 400 >/dev/null; sleep 3; layers "Home, among its rows"
    open_fresh 6; repeat_key 20 3; sleep 6; layers "Films, the menu open"
    repeat_key 22 1; sleep 1; keys tap 20 1 100 >/dev/null; sleep 3; repeat_key 22 1; sleep 2
    keys tap 20 3 400 >/dev/null; sleep 4; layers "Films, a category's posters"
    open_fresh 6; repeat_key 20 1; sleep 3; repeat_key 22 1; sleep 3; layers "the guide"
    crashed
  done
  # Small enough for the log, to look at: base64 -d.
  for p in plain.before.*.png plain.after.*.png; do
    python3 -c "import sys; from PIL import Image; Image.open(sys.argv[1]).convert('RGB').save('small.jpg', quality=72)" "$p"
    echo "=== picture $p"; base64 -w 200 small.jpg; echo "=== picture ends"
  done
  # The two versions should look the same.
  for p in plain.before.*.png; do python3 .github/speed-layers.py same "$p" "${p/before/after}"; done
  kill "$(cat pictures.pid)" 2>/dev/null
  echo "=== finished after $((SECONDS / 60)) minutes"; exit 0
fi
if [ "${ONLY:-}" = moving ]; then
  for round in 1 2; do
    if [ $round -eq 1 ]; then order="before after"; else order="after before"; fi
    for v in $order; do
      variant=$v; adb uninstall $PKG >/dev/null 2>&1; adb install -r "$v.apk" >/dev/null; compiled
      adb shell am start -W -n $ACT >/dev/null; sleep 4
      extras_moving $v
    done
  done
  python3 .github/speed-extras.py compare lib.numbers.before lib.numbers.after
  kill "$(cat pictures.pid)" 2>/dev/null
  echo "=== finished after $((SECONDS / 60)) minutes"; exit 0
fi
for round in $(seq 1 $ROUNDS); do
  if [ $((round % 2)) -eq 1 ]; then order="before after"; else order="after before"; fi
  # What this round has time for, going by the last: all the extras, the first half (7 minutes less), or none.
  began=$SECONDS; spare=$((LIMIT - SECONDS - ${took:-0})); half=yes; all=yes
  if [ $spare -lt 0 ]; then all=no; echo "=== round $round: no time for memory and the long show"; fi
  if [ $spare -lt -420 ]; then half=no; echo "=== round $round: no time for the other extras either"; fi
  for v in $order; do
    measure $v
    [ "$round" -eq "$ROUNDS" ] && where $v
    [ $half = yes ] && extras $v
    [ $all = yes ] && extras_library $v
    if [ "$round" -eq 1 ]; then big=$SECONDS; extras_big $v; began=$((began + SECONDS - big)); fi
  done
  took=$((SECONDS - began))
done
finish
[ "${USED:-no}" = yes ] && { adb install -r after.apk >/dev/null; used; }
exit 0
