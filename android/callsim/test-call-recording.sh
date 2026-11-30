#!/usr/bin/env bash
# Call recording on a real phone, with no SIM card or calling app needed:
# the stand-in (callsim) does what Signal does in a call, playing "the other
# person" as a 1 kHz tone, half a second on and half off, on the speaker.
#
#   android/callsim/test-call-recording.sh <adb serial>
#
# 1. Control: an ordinary recording while the stand-in is in a call is muted
#    by Android (proof the stand-in behaves like a calling app).
# 2. Call recording on, asking: the notification's Record call records the
#    call, unmuted, and the recording stops when the call ends.
# 3. Record every call (switched on in the app's Settings): it starts by itself.
# Each call recording must hold the tone; the control must be silent then.
#
# Needs the debug APKs (./gradlew :app:assembleDebug :callsim:assembleDebug),
# gst-launch-1.0 and python3. Leaves call recording on and both apps installed.
set -euo pipefail
S=${1:?usage: $0 <adb serial>}
HERE=$(cd "$(dirname "$0")" && pwd)
ANDROID=$(dirname "$HERE")
OUT=${OUT:-$ANDROID/app/build/calltest/$S}
mkdir -p "$OUT"
APP=io.github.fennec.recorder
SVC=$APP/io.github.fennec.recorder.call.CallWatchService
a() { adb -s "$S" "$@"; }
log() { a logcat -d -s FennecRecorder FennecCall FennecCallSim; }
# VOL: the stand-in's voice-call volume in percent (the tone plays out loud).
call() { a shell am start -n io.github.fennec.callsim/.CallActivity --es cmd "$1" --ei vol "${VOL:-30}" >/dev/null 2>&1; }
# Whatever happens, the stand-in's call (and its tone) ends with the script.
trap 'call stop; a shell cmd statusbar collapse' EXIT

# Taps the first node whose text or content-desc is exactly $1 (in the app or the shade),
# or with $2, the first such node after the one that says $2.
tap() {
    a shell uiautomator dump /sdcard/fennec-ui.xml >/dev/null
    local b
    b=$(a shell cat /sdcard/fennec-ui.xml | python3 -I -c '
import re, sys
want, after = sys.argv[1], sys.argv[2]
says = lambda n, w: f"text=\"{w}\"" in n or f"content-desc=\"{w}\"" in n
for n in re.finditer(r"<node [^>]*>", sys.stdin.read()):
    n = n.group(0)
    if after and says(n, after):
        after = ""
    elif not after and says(n, want):
        x1, y1, x2, y2 = map(int, re.search(r"bounds=\"\[(\d+),(\d+)\]\[(\d+),(\d+)\]\"", n).groups())
        print((x1 + x2) // 2, (y1 + y2) // 2); break
' "$1" "${2:-}")
    [ -n "$b" ] || { echo "not on screen: $1" >&2; return 1; }
    a shell input tap $b
}

# The id of the last recording that stopped, and checks it in the log.
last_stopped() { log | grep -oE 'recording [0-9a-f-]+ stopped' | tail -1 | awk '{print $2}'; }

# Per quarter second: level (dBFS) and the tone's share of it.
analyse() {
    local id=$1 name=$2
    a exec-out run-as $APP cat "files/recordings/$id.aac" >"$OUT/$name.aac"
    gst-launch-1.0 -q filesrc location="$OUT/$name.aac" ! decodebin ! audioconvert ! audioresample \
        ! audio/x-raw,format=S16LE,channels=1,rate=8000 ! filesink location="$OUT/$name.raw"
    python3 -I - "$OUT/$name.raw" <<'EOF'
import sys, math, array
x = array.array("h"); x.frombytes(open(sys.argv[1], "rb").read())
rate, win = 8000, 2000
k = 2 * math.cos(2 * math.pi * 1000 / rate)
tone = silent = 0; n = 0
for i in range(0, len(x) - win, win):
    s1 = s2 = e = 0.0
    for v in x[i:i + win]:
        v /= 32768; e += v * v; s0 = v + k * s1 - s2; s2, s1 = s1, s0
    p = (s1 * s1 + s2 * s2 - k * s1 * s2) * 2 / win
    lvl = 10 * math.log10(e / win + 1e-12)
    n += 1; tone += p / (e + 1e-12) > 0.3 and lvl > -50; silent += lvl < -95
print(f"{len(x) / rate:.1f} s, {tone}/{n} quarter seconds with the tone, {silent} digitally silent")
EOF
}

echo "== installing"
a install -r -g "$ANDROID/app/build/outputs/apk/debug/app-debug.apk" >/dev/null
a install -r -g "$ANDROID/callsim/build/outputs/apk/debug/callsim-debug.apk" >/dev/null
a shell input keyevent KEYCODE_WAKEUP
a shell wm dismiss-keyguard || true
a shell cmd statusbar collapse
a shell settings put secure enabled_accessibility_services null
# Past the welcome, with Record every call off (a test phone's settings are replaced).
a shell am force-stop $APP
a shell "run-as $APP sh -c 'mkdir -p shared_prefs && echo \"<?xml version=\\\"1.0\\\" encoding=\\\"utf-8\\\" standalone=\\\"yes\\\" ?><map><boolean name=\\\"welcomed\\\" value=\\\"true\\\" /></map>\" > shared_prefs/settings.xml'"
sleep 2

echo "== 1. control: an ordinary recording during a call"
a logcat -c
a shell am start -n $APP/.MainActivity -a $APP.RECORD_NOW >/dev/null 2>&1
sleep 4
call start; sleep 8; call stop; sleep 2
a shell am start -n $APP/.MainActivity >/dev/null 2>&1; sleep 2
tap "Stop and save"; sleep 2
log | grep -E "silenced|stopped" | tail -3
analyse "$(last_stopped)" control

echo "== 2. call recording on: Record call from the notification"
a shell settings put secure enabled_accessibility_services $SVC
a shell settings put secure accessibility_enabled 1
sleep 3
a logcat -c
a shell input keyevent KEYCODE_HOME; sleep 1
call start; sleep 4
a shell cmd statusbar expand-notifications; sleep 2
# One UI shows the notification collapsed, the button under Expand.
tap "Record call" 2>/dev/null || { tap "Expand" "Record this call?"; sleep 1; tap "Record call"; }
sleep 10
call stop; sleep 5
a shell cmd statusbar collapse
log | grep -E "call (started|ended)|started \(call|silenced|stopped" | tail -5
analyse "$(last_stopped)" ask

echo "== 3. Record every call, switched on in Settings"
a shell am start -n $APP/.MainActivity >/dev/null 2>&1; sleep 2
tap "Settings"; sleep 2
# Scrolls a third of the screen at a time, so the switch is not scrolled past on a small screen.
H=$(a shell wm size | grep -oE '[0-9]+x[0-9]+' | tail -1 | cut -dx -f2)
for _ in 1 2 3 4 5 6 7 8; do tap "Record every call" 2>/dev/null && break; a shell input swipe 300 $((H * 2 / 3)) 300 $((H / 3)) 400; sleep 1; done
a shell run-as $APP cat shared_prefs/settings.xml | grep -q '"auto_record_calls" value="true"' || { echo "Record every call did not switch on" >&2; exit 1; }
sleep 1
a logcat -c
a shell input keyevent KEYCODE_HOME; sleep 1
call start; sleep 10; call stop; sleep 5
log | grep -E "call (started|ended)|started \(call|silenced|stopped" | tail -5
analyse "$(last_stopped)" auto
echo "files in $OUT"
