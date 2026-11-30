#!/bin/sh
# Runs the comparison suite with Maven and Gradle (ING-25, ADR-0011 rule 2,
# docs/benchmarks.md#comparison-with-maven-and-gradle) and writes JSON to build/compare/:
# speed-<stamp>.json (ingot.bench/1, kind "comparison") and setup-<stamp>.json (setup cost).
# Everything runs on this machine against a private registry on 127.0.0.1; the only network
# access is Maven Central, once, to seed the plugins of each Maven version.
#
# Usage: scripts/compare.sh [--speed-only | --setup-only] [--keep] [speed runner options]
#
#   --speed-only   only the speed scenarios
#   --setup-only   only the setup cost (scripts/compare/setup)
#   --keep         keep build/compare/work (Maven seeds, Gradle homes, projects) afterwards
#
# Other options go to the speed runner, for example --runs 5 --latencies 0,50
# --variants maven-3.9,gradle,ingot-gradle --scenarios cold,no-op --daemons warm.
set -eu

root=$(cd "$(dirname "$0")/.." && pwd)
mode=all
keep=0
while [ $# -gt 0 ]; do
  case "$1" in
    --speed-only) mode=speed ;;
    --setup-only) mode=setup ;;
    --keep) keep=1 ;;
    -h|--help) sed -n '2,17p' "$0" | sed 's/^# \{0,1\}//'; exit 0 ;;
    *) break ;;
  esac
  shift
done

command -v git >/dev/null 2>&1 || { echo "compare: git is required" >&2; exit 1; }
[ -x "$(git --exec-path)/git-http-backend" ] || { echo "compare: git http-backend is required (it ships with git)" >&2; exit 1; }

maven39=3.9.16
maven4=4.0.0-rc-5
cd "$root"
# The Maven distributions are the ones the extension's functional tests use (Gradle caches
# the zips); the Gradle distribution is this build's wrapper.
./gradlew -q :ingot-cli:installDist :ingot-bench:installDist :ingot-core:jar :ingot-gradle-plugin:jar \
  :ingot-maven-extension:jar ":ingot-maven-extension:unpackMaven-$maven39" ":ingot-maven-extension:unpackMaven-$maven4"
java_home=$(./gradlew -q :ingot-bench:printJavaHome)
gradle_home=$(./gradlew -q :ingot-bench:printGradleHome)
version=$(sed -n 's/^version=//p' gradle.properties)
JAVA_HOME="$java_home"
export JAVA_HOME
unset JAVA_OPTS JAVA_TOOL_OPTIONS MAVEN_OPTS MAVEN_ARGS GRADLE_OPTS INGOT_OPTS || true

out="$root/build/compare"
work="$out/work"
mkdir -p "$out"
stamp=$(date -u +%Y%m%dT%H%M%SZ)
dist="$root/ingot-maven-extension/build/maven-test"
set -- \
  --maven39 "$dist/distribution-$maven39/apache-maven-$maven39" \
  --maven4 "$dist/distribution-$maven4/apache-maven-$maven4" \
  --gradle "$gradle_home" \
  --ingot "$root/ingot-cli/build/install/ingot/bin/ingot" \
  --plugin-jar "$root/ingot-gradle-plugin/build/libs/ingot-gradle-plugin-$version.jar" \
  --core-jar "$root/ingot-core/build/libs/ingot-core-$version.jar" \
  --extension-jar "$root/ingot-maven-extension/build/libs/ingot-maven-extension-$version.jar" \
  --ingot-version "$version" \
  --java-home "$java_home" \
  "$@"
cp_="$root/ingot-bench/build/install/ingot-bench/lib/*"

if [ "$mode" != speed ]; then
  echo "compare: setup cost" >&2
  # Only the tool locations apply to the setup cost; speed options are ignored there.
  "$JAVA_HOME/bin/java" -cp "$cp_" br.com.febasi.ingot.bench.compare.SetupCost \
    --steps "$root/scripts/compare/setup" --work "$work/setup" --out "$out/setup-$stamp.json" "$@"
fi
if [ "$mode" != setup ]; then
  echo "compare: speed" >&2
  "$JAVA_HOME/bin/java" -cp "$cp_" br.com.febasi.ingot.bench.compare.CompareRunner \
    --work "$work" --out "$out/speed-$stamp.json" --repo "$root" "$@"
fi
if [ "$keep" = 0 ]; then
  rm -rf "$work"
fi
