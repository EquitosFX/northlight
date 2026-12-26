#!/usr/bin/env bash
# Measures Skyfall on an emulator: how long a cold start takes, how long screens take to open, how smoothly
# the menu moves, and that nothing crashes while moving through every screen. Compares the build published
# now ("before") with this branch's release build ("after"), taking turns: the emulator speeds up and slows
# down as it goes along, and with one after the other the same build came out 7% apart from itself.
set -u
PKG=app.tvplayer
ACT=app.tvplayer/.MainActivity
ROUNDS=3
adb wait-for-device
key() { for k in "$@"; do adb shell input keyevent "$k"; done; }
repeat_key() { local all=""; for i in $(seq 1 "$2"); do all="$all $1"; done; adb shell input keyevent $all; }
median() { tr ' ' '\n' | grep -E '^[0-9]+$' | sort -n | awk '{a[NR]=$1} END {if (NR) print a[int((NR+1)/2)]; else print "-"}'; }
curl -sL -o before.apk https://github.com/EquitosFX/northlight/releases/latest/download/northlight.apk
cp app/build/outputs/apk/release/app-release.apk after.apk
rm -f starts.* menus.* timings.*
for variant in before after; do
  echo "$variant: size $(du -k "$variant.apk" | cut -f1) KB, startup profile: $(unzip -l "$variant.apk" | grep -c 'assets/dexopt/baseline.prof$')"
done
measure() {
  variant=$1
  adb uninstall $PKG >/dev/null 2>&1
  adb install -r "$variant.apk" >/dev/null || { echo "$variant: install failed"; return; }
  # Let Android compile the startup profile, as it does on a real box.
  # (The profile is put in place first: asking for the compiling alone finds none.)
  adb shell am broadcast -a androidx.profileinstaller.action.INSTALL_PROFILE $PKG/androidx.profileinstaller.ProfileInstallReceiver >/dev/null
  sleep 2
  adb shell am force-stop $PKG
  adb shell cmd package compile -f -m speed-profile $PKG >/dev/null 2>&1
  sleep 5
  adb logcat -c
  for i in $(seq 1 7); do
    adb shell am force-stop $PKG
    sleep 2
    t=$(adb shell am start -W -n $ACT | tr -d '\r' | awk -F': ' '/TotalTime/ {print $2}')
    [ "$i" -gt 1 ] && echo "$t" >> "starts.$variant"
    sleep 4
  done
  # Up and down the menu (each section opens behind it on the way).
  adb shell dumpsys gfxinfo $PKG reset >/dev/null
  repeat_key 20 10
  repeat_key 19 10
  sleep 2
  adb shell dumpsys gfxinfo $PKG | tr -d '\r' | grep -E "Total frames rendered|Janky frames|50th percentile|90th percentile|99th percentile" | tr '\n' ' ' | tr -s ' ' >> "menus.$variant"
  echo >> "menus.$variant"
  # Into each section and about a bit, then back to the menu: nothing should crash.
  for section in $(seq 1 10); do
    key 22 20 22 20 21 4
    sleep 1
    key 4 20
    sleep 1
  done
  # Settings: every pane.
  key 19
  sleep 1
  key 22
  for pane in $(seq 1 7); do key 20 23; sleep 1; done
  key 4 4
  sleep 2
  adb logcat -d -s SkyfallTiming | tr -d '\r' >> "timings.$variant"
  echo "$variant: memory: $(adb shell dumpsys meminfo $PKG | tr -d '\r' | grep -E 'TOTAL PSS|TOTAL:' | head -1 | tr -s ' ')"
  if adb logcat -d | grep -q "FATAL EXCEPTION"; then
    echo "$variant: CRASHED"
    adb logcat -d | grep -A25 "FATAL EXCEPTION" | head -50
  elif ! adb shell pidof $PKG >/dev/null; then
    echo "$variant: CLOSED (no longer running)"
    adb logcat -d | grep -iE "AndroidRuntime|$PKG" | tail -30
  else
    echo "$variant: no crashes"
  fi
}
# (A first go to settle the emulator down, not counted.)
measure before >/dev/null; rm -f starts.* menus.* timings.*
for round in $(seq 1 $ROUNDS); do
  if [ $((round % 2)) -eq 1 ]; then measure before; measure after; else measure after; measure before; fi
done
for variant in before after; do
  echo "$variant: cold starts (ms): $(sort -n "starts.$variant" | tr '\n' ' ')  median $(cat "starts.$variant" | median)"
  sed "s/^/$variant: menu:/" "menus.$variant"
  for name in "Start-up" "TV guide" "Films" "Series"; do
    echo "$variant: $name: median $(sed -n "s/.*SkyfallTiming: $name \([0-9]*\) ms.*/\1/p" "timings.$variant" | median) ms of $(grep -c "SkyfallTiming: $name [0-9]* ms" "timings.$variant")"
  done
done
