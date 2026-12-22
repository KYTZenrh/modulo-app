#!/usr/bin/env bash
# Full-length soak: plays one complete track per strategy through the real pipeline (harness
# "full" mode) and prints where playback stopped if it did not reach the end.
# Usage: tools/soak.sh <adb-serial> <label> <videoId> [strategies...]
# Reports are saved on the device (Settings > Test harness) and summarized here.
set -u
export MSYS_NO_PATHCONV=1
ADB="${ADB:-$LOCALAPPDATA/Android/Sdk/platform-tools/adb.exe}"
SERIAL="$1"; LABEL="$2"; VID="$3"; shift 3
if [ $# -gt 0 ]; then STRATS=("$@"); else STRATS=(itx-direct itx-direct-pot newpipe minimal-visionos); fi
a() { "$ADB" -s "$SERIAL" "$@"; }

a shell am start -n dev.modulo.app/.ui.MainActivity >/dev/null 2>&1
sleep 4
for s in "${STRATS[@]}"; do
  a logcat -c
  a shell am broadcast -n dev.modulo.app/.debug.DebugReceiver -a dev.modulo.debug.HARNESS \
    --es ids "$VID" --es mode full --es label "$LABEL-$s" --es strategy "$s" --ez mute true >/dev/null
  line=""
  for i in $(seq 1 90); do   # poll up to ~7.5 min for the harness result
    line=$(a logcat -d -v brief -s ModuloHarness:I | grep -m1 '\] result ')
    [ -n "$line" ] && break
    sleep 5
  done
  echo "$LABEL | $s | ${line#*result }" | sed -E 's/"attempts":\[[^]]*\],?//'
done
