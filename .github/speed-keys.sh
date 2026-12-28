#!/system/bin/sh
# Runs on the emulator: remote buttons pressed at a steady pace, or held, through its own keyboard. ("input keyevent"
# can do neither: each go takes most of a second to start, and it never holds a button.)
#   speed-keys.sh DEVICE tap KEY TIMES GAP_MS      speed-keys.sh DEVICE hold KEY SECONDS
# KEY is Android's number for it. DEVICE "-": no keyboard that works, so "input keyevent" after all.
dev=$1; how=$2; key=$3
case $key in 19) code=103;; 20) code=108;; 21) code=105;; 22) code=106;; *) echo "keys: can't press $key"; exit 0;; esac
send() { sendevent "$dev" 1 "$code" "$1"; sendevent "$dev" 0 0 0; }
# Thousandths of a second, from the last few digits of the clock (the shell's sums are too small for all of it).
now() { local t=$EPOCHREALTIME s u; s=${t%.*}; u=${t#*.}; s=$((s % 100000)); u=1${u%???}; echo $((s * 1000 + u - 1000)); }
nap() { [ "$1" -gt 0 ] || return 0; local f=$(($1 % 1000 + 1000)); sleep "$(($1 / 1000)).${f#1}"; }
clock=no; case ${EPOCHREALTIME:-} in *.??????) clock=yes;; esac
if [ "$how" = hold ]; then
  if [ "$dev" = - ]; then
    all=; i=0; while [ $i -lt $(($4 * 20)) ]; do all="$all $key"; i=$((i + 1)); done
    input keyevent $all; echo "keys: $(($4 * 20)) presses in a row (this emulator can't hold a button)"
  else
    send 1; sleep "$4"; send 0; echo "keys: held for $4 s"
  fi
  exit 0
fi
times=$4; gap=$5; i=0
[ $clock = yes ] && start=$(now)
while [ $i -lt "$times" ]; do
  if [ "$dev" = - ]; then input keyevent "$key"; else send 1; send 0; fi
  i=$((i + 1))
  # Each press is due a set time after the first, so the time spent pressing doesn't add up.
  if [ $clock = yes ]; then nap $((start + i * gap - $(now))); else nap "$gap"; fi
done
[ $clock = yes ] && echo "keys: $times presses, one every $((($(now) - start) / times)) ms" || echo "keys: $times presses"
