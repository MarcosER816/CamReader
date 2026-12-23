#!/usr/bin/env bash
# Runs bench test classes side by side, one JVM each, without the Android build (D-057).
#   tools/bench/run.sh [-j N] com.motionscout.track.TrackHoldTest com.motionscout.capture.CaptureReplayTest@crosswalk_close_call ...
# "Class@clip[,clip]" runs a replay on those clips only (MOTIONSCOUT_CLIPS). Logs: tools/bench/build/logs/. Exit 1 if any fails.
set -uo pipefail
root=$(cd "$(dirname "$0")/../.." && pwd); jobs=4
[ "${1:-}" = "-j" ] && { jobs=$2; shift 2; }
"$root/gradlew" -q -p "$root/tools/bench" benchClasspath || exit 1
. "$root/tools/bench/build/bench.env"
export BENCH_CP BENCH_NATIVES LOGS="$root/tools/bench/build/logs"; mkdir -p "$LOGS"; cd "$root/app"
one() {
  cls=${1%%@*}; clips=; [ "$1" != "$cls" ] && clips=${1#*@}
  log="$LOGS/$1.log"
  MOTIONSCOUT_CLIPS=$clips LD_LIBRARY_PATH=$BENCH_NATIVES java -Xmx${BENCH_HEAP:-1g} -Dopencv.java.lib="$BENCH_NATIVES/libopencv_java.so" -cp "$BENCH_CP" org.junit.runner.JUnitCore "$cls" > "$log" 2>&1
  r=$?; echo "$([ $r = 0 ] && echo ok || echo FAIL) $1: $(grep -E '^OK|^Tests run|^Time' "$log" | tr '\n' ' ')"; return $r
}
export -f one
printf '%s\n' "$@" | xargs -P "$jobs" -I{} bash -c 'one {}'
