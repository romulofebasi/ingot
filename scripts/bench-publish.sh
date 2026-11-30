#!/bin/sh
# Records one benchmark run on the bench-results branch and regenerates the history page
# (docs/benchmarks.md#history). The branch holds data only and shares no history with main:
#
#   runs/<UTC stamp>-<short commit>/scenarios.json   ingot.bench/1 from scripts/bench.sh
#   runs/<UTC stamp>-<short commit>/jmh.json         JMH results (optional)
#   runs/<UTC stamp>-<short commit>/meta.json        trigger, ref, commit, workflow run
#   index.html                                       self-contained page with inline SVG charts
#   README.md                                        latest change per cell, rendered by GitHub
#
# Usage: scripts/bench-publish.sh --scenarios <file> [--jmh <file>] [options]
#
#   --trigger <text>   What started the run (schedule, push, workflow_dispatch, manual)
#   --ref <text>       Branch or tag that was measured
#   --run-url <url>    Link to the workflow run
#   --remote <name>    Remote name or URL that holds the branch (default origin)
#   --branch <name>    Default bench-results
#   --page-out <dir>   Also copy index.html and README.md here (default build/bench/history)
#   --dry-run          Commit in a scratch clone of the branch but do not push
#
# Needs ingot-bench installed (scripts/bench.sh does it). The commit message hook and the
# pre-push gate are skipped on purpose: this branch holds measurements, not code.
set -eu

root=$(cd "$(dirname "$0")/.." && pwd)
scenarios=
jmh=
trigger=manual
ref=
run_url=
remote=origin
branch=bench-results
page_out="$root/build/bench/history"
dry_run=0
while [ $# -gt 0 ]; do
  case "$1" in
    --dry-run) dry_run=1; shift; continue ;;
  esac
  [ $# -ge 2 ] || { echo "bench-publish: $1 needs a value" >&2; exit 2; }
  case "$1" in
    --scenarios) scenarios=$2 ;;
    --jmh) jmh=$2 ;;
    --trigger) trigger=$2 ;;
    --ref) ref=$2 ;;
    --run-url) run_url=$2 ;;
    --remote) remote=$2 ;;
    --branch) branch=$2 ;;
    --page-out) page_out=$2 ;;
    *) echo "bench-publish: unknown option $1 (see the header of $0)" >&2; exit 2 ;;
  esac
  shift 2
done
[ -n "$scenarios" ] && [ -f "$scenarios" ] || { echo "bench-publish: --scenarios <file> is required" >&2; exit 2; }
[ -z "$jmh" ] || [ -f "$jmh" ] || { echo "bench-publish: no such file $jmh" >&2; exit 2; }

cd "$root"
lib="$root/ingot-bench/build/install/ingot-bench/lib"
[ -d "$lib" ] || { echo "bench-publish: run ./gradlew :ingot-bench:installDist first" >&2; exit 2; }
java_home=${JAVA_HOME:-$(./gradlew -q :ingot-bench:printJavaHome)}

commit=$(git rev-parse HEAD)
short=$(git rev-parse --short=7 HEAD)
stamp=$(date -u +%Y%m%dT%H%M%SZ)
url=$(git remote get-url "$remote" 2>/dev/null || printf '%s' "$remote")

# A scratch clone of the data branch only: main's checkout and its metadata stay untouched.
scratch=$(mktemp -d "${TMPDIR:-/tmp}/ingot-bench-publish.XXXXXX")
trap 'rm -rf "$scratch"' EXIT INT TERM
work="$scratch/branch"
run="$scratch/run"
# The token actions/checkout configured for this checkout, if any, authenticates the clone.
header=$(git config --get "http.https://github.com/.extraheader" 2>/dev/null || true)
if [ -n "$header" ]; then
  GIT_CONFIG_COUNT=1
  GIT_CONFIG_KEY_0=http.https://github.com/.extraheader
  GIT_CONFIG_VALUE_0=$header
  export GIT_CONFIG_COUNT GIT_CONFIG_KEY_0 GIT_CONFIG_VALUE_0
fi
g() { # git in the scratch clone, without hooks and as the bot
  git -C "$work" -c core.hooksPath=/dev/null -c user.name="github-actions[bot]" -c user.email="41898282+github-actions[bot]@users.noreply.github.com" "$@"
}

mkdir -p "$run"
cp "$scenarios" "$run/scenarios.json"
[ -z "$jmh" ] || cp "$jmh" "$run/jmh.json"
json() { printf '%s' "$1" | sed 's/\\/\\\\/g; s/"/\\"/g'; }
cat > "$run/meta.json" <<EOF
{
  "trigger": "$(json "$trigger")",
  "ref": "$(json "$ref")",
  "commit": "$commit",
  "runUrl": "$(json "$run_url")"
}
EOF

git init --quiet "$work"
g remote add origin "$url"
if g fetch --quiet --depth 1 origin "refs/heads/$branch" 2>/dev/null; then
  g checkout --quiet -b "$branch" FETCH_HEAD
else
  echo "bench-publish: $branch does not exist yet; starting it" >&2
  g checkout --quiet --orphan "$branch"
fi

record() { # adds this run on top of the checked-out branch and rebuilds the page from every run
  mkdir -p "$work/runs"
  name="$stamp-$short"
  n=2
  while [ -e "$work/runs/$name" ]; do name="$stamp-$short-$n"; n=$((n + 1)); done
  cp -R "$run" "$work/runs/$name"
  "$java_home/bin/java" -cp "$lib/*" br.com.febasi.ingot.bench.report.HistoryPage \
    --runs "$work/runs" --html "$work/index.html" --markdown "$work/README.md"
  g add -A
  g commit --quiet -m "bench: record $short ($trigger${ref:+, $ref})"
}
record
mkdir -p "$page_out"
cp "$work/index.html" "$work/README.md" "$page_out/"

if [ "$dry_run" = 1 ]; then
  echo "bench-publish: dry run, not pushed; page in $page_out" >&2
  exit 0
fi
attempt=1
until g push --quiet origin "HEAD:refs/heads/$branch"; do
  [ "$attempt" -lt 3 ] || { echo "bench-publish: push failed" >&2; exit 1; }
  attempt=$((attempt + 1))
  # Another run recorded first: start again from the branch as it is now.
  g fetch --quiet --depth 1 origin "refs/heads/$branch"
  g reset --quiet --hard FETCH_HEAD
  record
done
echo "bench-publish: recorded runs/$name on $branch" >&2
