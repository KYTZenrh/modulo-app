#!/usr/bin/env bash
# Cold vs warm time-to-first-audio, through the real pipeline (harness "start" mode, full chain).
# Each round: force-stop the app (cold process), then play N tracks back to back.
#   cold = first track of a round (process start + first extractor/connection setup)
#   warm = the following tracks in the same process (each still a never-resolved track)
# Usage: tools/ttfa.sh <adb-serial> <label> [rounds]
set -u
export MSYS_NO_PATHCONV=1
ADB="${ADB:-$LOCALAPPDATA/Android/Sdk/platform-tools/adb.exe}"
SERIAL="$1"; LABEL="$2"; ROUNDS="${3:-3}"
a() { "$ADB" -s "$SERIAL" "$@"; }
SETS=(
  "dQw4w9WgXcQ,kJQP7kiw5Fk,9bZkp7q19f0,JGwWNGJdvx8,OPf0YbXqDm0"
  "fJ9rUzIMcZQ,hTWKbfoikeg,RgKAFK5djSk,YQHsXMglC9A,CevxZvSJLk8"
  "60ItHLz5WEA,lp-EO5I60KA,2Vv-BfVoq4g,uelHwf8o7_U,09R8_2nJtjg"
)
for r in $(seq 1 "$ROUNDS"); do
  ids="${SETS[$(( (r - 1) % ${#SETS[@]} ))]}"
  a shell am force-stop dev.modulo.app
  sleep 2
  a logcat -c
  a shell am broadcast -n dev.modulo.app/.debug.DebugReceiver -a dev.modulo.debug.HARNESS \
    --es ids "$ids" --es mode start --es label "$LABEL-ttfa-r$r" --ez mute true >/dev/null
  for i in $(seq 1 120); do
    a logcat -d -v brief -s ModuloHarness:I | grep -q SUMMARY && break
    sleep 3
  done
  a logcat -d -v brief -s ModuloHarness:I | grep '\] result ' | python -c "
import sys, json
for n, line in enumerate(sys.stdin):
    r = json.loads(line[line.index('{'):])
    print('round $r', 'COLD' if n == 0 else 'warm', r['id'], 'OK' if r['ok'] else 'FAIL', r.get('ttfaMs'), r.get('strategy'), r.get('client'), r.get('failureKind', ''))
"
done
