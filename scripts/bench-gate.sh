#!/bin/sh
# Pull request benchmark gate (ADR-0011 rule 3, docs/benchmarks.md#pull-request-gate).
#
# Builds the ingot command of a base revision and of the working tree, then measures both on
# this machine in interleaved rounds (base then head, head then base, ...) with the working
# tree's ingot-bench harness, and compares the medians of every run of each side. A gated cell
# fails only when the head is more than --threshold-pct percent AND more than --min-delta-ms
# milliseconds slower than the base. When the first comparison fails, --confirm-rounds more
# rounds run and the comparison is repeated over all rounds before the gate fails.
#
# Usage: scripts/bench-gate.sh [--base <rev>] [options]
#
#   --base <rev>           Revision to compare against (default origin/main). Pass the head
#                          commit itself to measure the noise of the machine (an A/A run).
#   --rounds <n>           Interleaved rounds per side (default 5)
#   --confirm-rounds <n>   Extra rounds before a failure is final (default 4; 0 disables)
#   --runs <n>             Measured runs per cell and round (default 3)
#   --warmup <n>           Discarded runs per cell and round (default 1)
#   --sizes <list>         Graph sizes (default 10)
#   --latencies <list>     Added latency in ms (default 0)
#   --scenarios <list>     Gated scenarios (default warm,no-op)
#   --threshold-pct <n>    Default 10 (ADR-0011)
#   --min-delta-ms <n>     Default 25 (ADR-0011)
#   --out <dir>            Results and report (default build/bench-gate)
#
# Exit status: 0 pass, 1 regression, 2 error.
set -eu

root=$(cd "$(dirname "$0")/.." && pwd)
base=origin/main
rounds=5
confirm=4
runs=3
warmup=1
sizes=10
latencies=0
scenarios=warm,no-op
threshold=10
min_delta=25
out="$root/build/bench-gate"
while [ $# -gt 0 ]; do
  [ $# -ge 2 ] || { echo "bench-gate: $1 needs a value" >&2; exit 2; }
  case "$1" in
    --base) base=$2 ;;
    --rounds) rounds=$2 ;;
    --confirm-rounds) confirm=$2 ;;
    --runs) runs=$2 ;;
    --warmup) warmup=$2 ;;
    --sizes) sizes=$2 ;;
    --latencies) latencies=$2 ;;
    --scenarios) scenarios=$2 ;;
    --threshold-pct) threshold=$2 ;;
    --min-delta-ms) min_delta=$2 ;;
    --out) out=$2 ;;
    *) echo "bench-gate: unknown option $1 (see the header of $0)" >&2; exit 2 ;;
  esac
  shift 2
done

command -v git >/dev/null 2>&1 || { echo "bench-gate: git is required" >&2; exit 2; }
[ -x "$(git --exec-path)/git-daemon" ] || { echo "bench-gate: git daemon is required" >&2; exit 2; }

cd "$root"
base_sha=$(git rev-parse --verify "$base^{commit}") || { echo "bench-gate: unknown revision $base" >&2; exit 2; }
head_sha=$(git rev-parse HEAD)
echo "bench-gate: base $base_sha, head $head_sha (working tree)" >&2

rm -rf "$out"
mkdir -p "$out/rounds"
scratch=$(mktemp -d "${TMPDIR:-/tmp}/ingot-bench-gate.XXXXXX")
# shellcheck disable=SC2329 # called by the trap
cleanup() {
  rm -rf "$scratch" "$out/work"
}
trap cleanup EXIT INT TERM

./gradlew -q :ingot-cli:installDist :ingot-bench:installDist
JAVA_HOME=$(./gradlew -q :ingot-bench:printJavaHome)
export JAVA_HOME
unset JAVA_OPTS INGOT_OPTS INGOT_BENCH_OPTS JAVA_TOOL_OPTIONS || true
cp -R "$root/ingot-cli/build/install/ingot" "$scratch/head-ingot"

echo "bench-gate: building the base" >&2
# An exported tree, not a worktree: the gate adds nothing to the repository's metadata.
mkdir "$scratch/base-src"
git archive "$base_sha" | tar -x -C "$scratch/base-src"
(cd "$scratch/base-src" && ./gradlew -q :ingot-cli:installDist)
cp -R "$scratch/base-src/ingot-cli/build/install/ingot" "$scratch/base-ingot"

bench="$root/ingot-bench/build/install/ingot-bench/bin/ingot-bench"
lib="$root/ingot-bench/build/install/ingot-bench/lib"

measure() { # side round; --repo records the head commit for both sides, the report names the base
  echo "bench-gate: round $2, $1" >&2
  "$bench" --ingot "$scratch/$1-ingot/bin/ingot" --repo "$root" --work "$out/work" \
    --out "$out/rounds/$1-$2.json" --scenarios "$scenarios" --sizes "$sizes" --latencies "$latencies" \
    --runs "$runs" --warmup "$warmup" >/dev/null
}

round() { # number; odd rounds measure the base first, even rounds the head first
  if [ $(($1 % 2)) = 1 ]; then measure base "$1"; measure head "$1"; else measure head "$1"; measure base "$1"; fi
}

compare() {
  set --
  for f in "$out"/rounds/base-*.json; do set -- "$@" --base "$f"; done
  for f in "$out"/rounds/head-*.json; do set -- "$@" --head "$f"; done
  status=0
  "$JAVA_HOME/bin/java" -cp "$lib/*" br.com.febasi.ingot.bench.report.Compare "$@" --scenarios "$scenarios" \
    --threshold-pct "$threshold" --min-delta-ms "$min_delta" --report "$out/report.md" || status=$?
  return "$status"
}

i=1
while [ "$i" -le "$rounds" ]; do round "$i"; i=$((i + 1)); done
status=0
compare || status=$?
if [ "$status" = 1 ] && [ "$confirm" -gt 0 ]; then
  echo "bench-gate: possible regression; $confirm confirmation rounds" >&2
  last=$((rounds + confirm))
  while [ "$i" -le "$last" ]; do round "$i"; i=$((i + 1)); done
  status=0
  compare || status=$?
fi

{
  echo
  echo "Base \`$base_sha\`, head \`$head_sha\`. Interleaved rounds, $runs runs and $warmup warmup per cell and round,"
  echo "sizes $sizes, latencies $latencies ms. Raw results: \`$out/rounds\`."
} >> "$out/report.md"
if [ -n "${GITHUB_STEP_SUMMARY:-}" ]; then cat "$out/report.md" >> "$GITHUB_STEP_SUMMARY"; fi
exit "$status"
