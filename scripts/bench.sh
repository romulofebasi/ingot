#!/bin/sh
# Runs the Ingot benchmarks (ADR-0011, docs/benchmarks.md) and writes JSON results to
# build/bench/: jmh-<stamp>.json (JMH microbenchmarks) and scenarios-<stamp>.json (git graph
# scenarios). Everything runs on this machine: a git daemon and a latency proxy on 127.0.0.1.
#
# Usage: scripts/bench.sh [--quick] [--jmh-only | --scenarios-only] [scenario runner options]
#
#   --quick            3 runs, no warmup, 10 packages, 0 and 50 ms, short JMH iterations
#   --jmh-only         only the JMH microbenchmarks
#   --scenarios-only   only the scenarios
#
# Other options go to the scenario runner, for example --runs 10 --sizes 10,100 --latencies 0,150
# --scenarios cold,no-op. Set JMH_ARGS to pass options to JMH (for example "-f 1 ResolveBenchmark").
set -eu

root=$(cd "$(dirname "$0")/.." && pwd)
quick=0
mode=all
while [ $# -gt 0 ]; do
  case "$1" in
    --quick) quick=1 ;;
    --jmh-only) mode=jmh ;;
    --scenarios-only) mode=scenarios ;;
    -h|--help) sed -n '2,14p' "$0" | sed 's/^# \{0,1\}//'; exit 0 ;;
    *) break ;;
  esac
  shift
done

command -v git >/dev/null 2>&1 || { echo "bench: git is required" >&2; exit 1; }
[ -x "$(git --exec-path)/git-daemon" ] || { echo "bench: git daemon is required (on Debian and Ubuntu it ships with git)" >&2; exit 1; }

cd "$root"
./gradlew -q :ingot-cli:installDist :ingot-bench:installDist
java_home=$(./gradlew -q :ingot-bench:printJavaHome)
JAVA_HOME="$java_home"
export JAVA_HOME
unset JAVA_OPTS INGOT_OPTS INGOT_BENCH_OPTS JAVA_TOOL_OPTIONS || true

out="$root/build/bench"
mkdir -p "$out"
stamp=$(date -u +%Y%m%dT%H%M%SZ)
lib="$root/ingot-bench/build/install/ingot-bench/lib"

if [ "$mode" != scenarios ]; then
  jmh_args=${JMH_ARGS:-}
  if [ "$quick" = 1 ] && [ -z "$jmh_args" ]; then
    jmh_args="-f 1 -wi 1 -i 2 -w 1s -r 1s"
  fi
  echo "bench: JMH microbenchmarks" >&2
  # shellcheck disable=SC2086 # jmh_args is a list of options.
  "$JAVA_HOME/bin/java" -cp "$lib/*" org.openjdk.jmh.Main -rf json -rff "$out/jmh-$stamp.json" $jmh_args
  echo "bench: wrote $out/jmh-$stamp.json" >&2
fi

if [ "$mode" != jmh ]; then
  if [ "$quick" = 1 ]; then
    set -- --runs 3 --warmup 0 --sizes 10 --latencies 0,50 "$@"
  fi
  echo "bench: scenarios" >&2
  "$root/ingot-bench/build/install/ingot-bench/bin/ingot-bench" \
    --ingot "$root/ingot-cli/build/install/ingot/bin/ingot" \
    --repo "$root" \
    --work "$out/work" \
    --out "$out/scenarios-$stamp.json" \
    "$@"
fi
