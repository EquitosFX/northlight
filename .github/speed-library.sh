#!/usr/bin/env bash
# With a big library already saved: start-up until Home has settled, and screens opening and moving, for the
# version published now ("before") and this branch ("after"), taking turns.
set -u
PKG=app.tvplayer
ACT=app.tvplayer/.MainActivity
ROUNDS=${ROUNDS:-2}
DATA=/data/data/$PKG
repeat_key() { local all=""; for i in $(seq 1 "$2"); do all="$all $1"; done; adb shell input keyevent $all; }
median() { grep -E '^[0-9]+$' | sort -n | awk '{a[NR]=$1} END {if (NR) print a[int((NR+1)/2)]; else print "-"}'; }
curl -sL -o before.apk https://github.com/EquitosFX/northlight/releases/latest/download/northlight.apk
cp app/build/outputs/apk/release/app-release.apk after.apk
adb wait-for-device
adb root; sleep 3; adb wait-for-device
adb shell setprop dalvik.vm.dex2oat-minidebuginfo true
adb push seed.db /data/local/tmp/seed.db >/dev/null
rm -f lib.*
# Compiled from its startup profile, as the in-app updater has Android do on the TV boxes. (The profile has to
# be put in place first: asking for the compiling alone finds none, and Skyfall then runs interpreted.)
compiled() {
  adb shell am broadcast -a androidx.profileinstaller.action.INSTALL_PROFILE $PKG/androidx.profileinstaller.ProfileInstallReceiver >/dev/null
  sleep 2
  adb shell am force-stop $PKG
  adb shell cmd package compile -f -m speed-profile $PKG >/dev/null 2>&1
  echo "$variant: $(adb shell dumpsys package dexopt | tr -d '\r' | grep -A3 "\[$PKG\]" | grep status | tr -s ' '), compiled code $(adb shell "du -k \$(dirname \$(pm path $PKG | head -1 | cut -d: -f2))/oat/*/base.odex" | cut -f1) KB"
}
put_library() {
  adb shell am start -W -n $ACT >/dev/null; sleep 4
  adb shell am force-stop $PKG; sleep 1
  adb shell "rm -f $DATA/databases/northlight.db*; cp /data/local/tmp/seed.db $DATA/databases/northlight.db; chown \$(stat -c %U:%G $DATA/files) $DATA/databases/northlight.db; restorecon -R $DATA/databases"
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
measure before >/dev/null; rm -f lib.*
for round in $(seq 1 $ROUNDS); do
  if [ $((round % 2)) -eq 1 ]; then order="before after"; else order="after before"; fi
  for v in $order; do measure $v; [ "$round" -eq "$ROUNDS" ] && where $v; done
done
for variant in before after; do
  echo "$variant: cold starts (ms): $(sort -n "lib.starts.$variant" | tr '\n' ' ') median $(median < "lib.starts.$variant")"
  for c in 1 2 3 4; do echo "$variant: opening, $(echo "main-thread waiting drawing everything-else" | cut -d' ' -f$c) ms: median $(cut -d' ' -f$c "lib.cpu.$variant" | median) of $(cut -d' ' -f$c "lib.cpu.$variant" | sort -n | tr '\n' ' ')"; done
  for name in "Start-up" "TV guide" "Films" "Series"; do
    echo "$variant: $name: $(sed -n "s/.*SkyfallTiming: $name \([0-9]*\) ms.*/\1/p" "lib.timings.$variant" | tr '\n' ' ') median $(sed -n "s/.*SkyfallTiming: $name \([0-9]*\) ms.*/\1/p" "lib.timings.$variant" | median)"
  done
  grep -o "SkyfallTiming: .*: .*" "lib.timings.$variant" | sort | uniq -c | sort -rn | head -40 | sed "s/^/$variant: /"
done
[ "${USED:-no}" = yes ] && { adb install -r after.apk >/dev/null; used; }
exit 0
