#!/usr/bin/env bash
# G1: background playback with the screen off for >= 30 minutes after an app switch.
# Starts a ~40 min queue, presses Home, opens Android Settings (app switch), turns the screen off
# (KEYCODE_SLEEP input event; no settings are changed), then logs once a minute via dumpsys:
# screen/wakefulness, plug state, Modulo process, media session state + position + track.
# NOTE: while USB is connected the phone is charging, so Doze/app-standby behave differently
# than on battery. An unplugged run is needed to cover that.
# Usage: tools/g1.sh <adb-serial> [minutes]
set -u
export MSYS_NO_PATHCONV=1
ADB="${ADB:-$LOCALAPPDATA/Android/Sdk/platform-tools/adb.exe}"
SERIAL="$1"; MIN="${2:-31}"
a() { "$ADB" -s "$SERIAL" "$@"; }
IDS="dQw4w9WgXcQ,kJQP7kiw5Fk,9bZkp7q19f0,fJ9rUzIMcZQ,JGwWNGJdvx8,OPf0YbXqDm0,hTWKbfoikeg,RgKAFK5djSk,YQHsXMglC9A,CevxZvSJLk8,60ItHLz5WEA,lp-EO5I60KA"

a shell input keyevent KEYCODE_WAKEUP
a shell am start -n dev.modulo.app/.ui.MainActivity >/dev/null; sleep 4
a shell am broadcast -n dev.modulo.app/.debug.DebugReceiver -a dev.modulo.debug.PLAY --es ids "$IDS" >/dev/null
sleep 15
a shell input keyevent KEYCODE_HOME; sleep 2
a shell am start -a android.settings.SETTINGS >/dev/null; sleep 3      # app switch
a shell input keyevent KEYCODE_SLEEP; sleep 3                         # screen off
echo "t_min | screen | wakefulness | plugged | modulo_pid | session state | position_s | track"
prev=-1; stalls=0
for m in $(seq 0 "$MIN"); do
  wake=$(a shell dumpsys power | grep -oE "mWakefulness=[A-Za-z]+" | head -1 | cut -d= -f2)
  disp=$(a shell dumpsys display | grep -oE "mScreenState=[A-Z_]+" | head -1 | cut -d= -f2)
  plug=$(a shell dumpsys battery | grep -E "^\s*(AC|USB|Wireless) powered: true" | awk '{print $1}' | tr '\n' ' ')
  pid=$(a shell pidof dev.modulo.app | tr -d '\r')
  st=$(a shell dumpsys media_session | grep -A10 "package=dev.modulo.app" | grep -oE "state=PlaybackState \{state=[A-Z_]+" | head -1 | sed 's/.*state=//')
  # Live player position/track from the app itself (debug STATE broadcast -> logcat).
  a logcat -c
  a shell am broadcast -n dev.modulo.app/.debug.DebugReceiver -a dev.modulo.debug.STATE >/dev/null
  sleep 2
  live=$(a logcat -d -s ModuloDebug:I | grep "debug.STATE" | tail -1)
  pos=$(echo "$live" | grep -oE '"positionMs":[0-9]+' | head -1 | cut -d: -f2)
  playing=$(echo "$live" | grep -oE '"isPlaying":[a-z]+' | head -1 | cut -d: -f2)
  title=$(echo "$live" | grep -oE '"current":\{[^}]*"title":"[^"]*' | grep -oE '"title":"[^"]*' | cut -d'"' -f4 | cut -c1-40)
  echo "$m | ${disp:-?} | ${wake:-?} | ${plug:-battery} | ${pid:-DEAD} | ${st:-none} playing=${playing:-?} | $(( ${pos:-0} / 1000 )) | ${title}"
  [ $m -lt "$MIN" ] && sleep 60
done
