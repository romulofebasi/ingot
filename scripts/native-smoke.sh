#!/bin/sh
#
# native-smoke.sh <ingot-binary> [expected-version]. Runs a native ingot binary through every
# command against local git fixture repositories, so a native image that lacks reachability
# metadata (a resource, a reflective call) fails before it is released. Needs only sh and git.
# Run by `./gradlew :ingot-cli:nativeSmokeTest` and by the native workflow. It also works on
# the JVM launcher (build/install/ingot/bin/ingot), which is how the tracing agent records
# the reachability metadata (docs/native-image.md).
set -eu

bin=$1
expected=${2:-}
case "$bin" in /*) ;; *) bin="$(pwd)/$bin" ;; esac
[ -x "$bin" ] || { echo "native-smoke: $bin is not an executable" >&2; exit 1; }

tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT INT TERM
export INGOT_HOME="$tmp/home"
export GIT_CONFIG_NOSYSTEM=1
export GIT_CONFIG_GLOBAL=/dev/null

fail() { echo "native-smoke: $*" >&2; exit 1; }
step() { echo "native-smoke: $*"; }
expect() { # expect <output> <needle> <what>
    case "$1" in *"$2"*) ;; *) fail "$3: expected \"$2\" in: $1" ;; esac
}
g() { git -c user.name=smoke -c user.email=smoke@example.com -c commit.gpgsign=false -c tag.gpgsign=false "$@"; }

# A two-level graph: app -> lib -> base, each a real repository tagged v1.0.0.
repo() { # repo <name> [dependency-line]
    d="$tmp/repos/$1"
    mkdir -p "$d/src/main/java"
    printf '[package]\nname = "%s"\n\n[dependencies]\n%s' "$1" "${2:-}" > "$d/ingot.toml"
    echo "class ${1}Smoke {}" > "$d/src/main/java/${1}Smoke.java"
    (cd "$d" && g init -q -b main && g add -A && g commit -qm init && g tag v1.0.0)
}
repo base
repo lib "\"example.com/smoke/base\" = { version = \"1.0.0\", git = \"file://$tmp/repos/base\" }
"

step "--version"
out=$("$bin" --version)
expect "$out" "ingot " "--version"
[ -z "$expected" ] || [ "$out" = "ingot $expected" ] || fail "--version printed \"$out\", expected \"ingot $expected\""

step "--help"
expect "$("$bin" --help)" "Usage: ingot" "--help"

step "usage error exits with 2"
status=0
"$bin" no-such-command 2>/dev/null || status=$?
[ "$status" = 2 ] || fail "an unknown command exited with $status, expected 2"

step "init (dry run on a Gradle build, then --yes on an empty directory)"
mkdir -p "$tmp/gradle-app"
printf 'rootProject.name = "gradle-app"\n' > "$tmp/gradle-app/settings.gradle.kts"
out=$("$bin" -C "$tmp/gradle-app" init)
expect "$out" "+    id(\"br.com.febasi.ingot\") version \"" "init dry run"
expect "$out" "dry run: 2 files would change" "init dry run"
[ ! -f "$tmp/gradle-app/ingot.toml" ] || fail "init without --yes wrote ingot.toml"
mkdir -p "$tmp/app"
expect "$("$bin" -C "$tmp/app" init --yes)" "wrote ingot.toml" "init --yes"
[ -f "$tmp/app/ingot.toml" ] || fail "init wrote no ingot.toml"
printf '\n"example.com/smoke/lib" = { version = "1.0.0", git = "file://%s/repos/lib" }\n' "$tmp" >> "$tmp/app/ingot.toml"

step "lock"
out=$("$bin" -C "$tmp/app" lock)
expect "$out" "resolved 2 packages (2 git, 0 maven)" "lock"
expect "$out" "wrote ingot.lock" "lock"

step "lock --locked (no-op fast path)"
out=$("$bin" -C "$tmp/app" lock --locked)
expect "$out" "from ingot.lock and the cache" "lock --locked"
expect "$out" "ingot.lock is up to date" "lock --locked"

step "doctor"
out=$("$bin" -C "$tmp/app" doctor) || fail "doctor reported a failure: $out"
expect "$out" "ingot.lock is up to date with ingot.toml" "doctor"
expect "$("$bin" -C "$tmp/app" doctor --json --online)" "\"schema\": \"ingot.doctor/1\"" "doctor --json --online"

step "resolve"
expect "$("$bin" -C "$tmp/app" resolve)" "example.com/smoke/base 1.0.0" "resolve"

step "tree"
expect "$("$bin" -C "$tmp/app" tree)" "example.com/smoke/lib 1.0.0" "tree"

step "why, why-not"
expect "$("$bin" -C "$tmp/app" why example.com/smoke/base)" "<- decisive" "why"
expect "$("$bin" -C "$tmp/app" why example.com/smoke/base --json)" "ingot.why/1" "why --json"
expect "$("$bin" -C "$tmp/app" why-not example.com/smoke/base 2.0.0 --json)" "\"reason\": \"major\"" "why-not --json"

step "fetch --verify"
expect "$("$bin" -C "$tmp/app" fetch --verify)" "verified 2 packages" "fetch"

step "model"
expect "$("$bin" -C "$tmp/app" model)" "ingot.model/1" "model"

step "model --no-fetch, resolve --json"
expect "$("$bin" -C "$tmp/app" model --no-fetch)" "ingot.model/1" "model --no-fetch"
expect "$("$bin" -C "$tmp/app" resolve --json)" "ingot.model/1" "resolve --json"

step "lock --refresh, fetch --refresh"
expect "$("$bin" -C "$tmp/app" lock --refresh)" "ingot.lock is up to date" "lock --refresh"
expect "$("$bin" -C "$tmp/app" fetch --refresh)" "2 packages" "fetch --refresh"

# A copy of app whose [package] table opts in to a transport (vendor, import).
transport() { # transport <name> -> $tmp/app-<name>
    mkdir -p "$tmp/app-$1"
    cp "$tmp/app/ingot.lock" "$tmp/app-$1/"
    awk -v t="$1" '{ print } /^\[package\]$/ { print "transport = \"" t "\"" }' "$tmp/app/ingot.toml" > "$tmp/app-$1/ingot.toml"
}

step "vendor, vendor --verify"
transport vendor
expect "$("$bin" -C "$tmp/app-vendor" vendor)" "vendor" "vendor"
[ -d "$tmp/app-vendor/vendor/ingot" ] || fail "vendor wrote no vendor/ingot"
"$bin" -C "$tmp/app-vendor" vendor --verify > /dev/null

step "fetch --export, fetch --import"
expect "$("$bin" -C "$tmp/app" fetch --export "$tmp/bundle")" "exported 2 packages" "fetch --export"
transport import
INGOT_HOME="$tmp/import-home" "$bin" -C "$tmp/app-import" fetch --import "$tmp/bundle" > /dev/null
INGOT_HOME="$tmp/import-home" "$bin" -C "$tmp/app-import" lock --locked > /dev/null

step "ide sync"
"$bin" -C "$tmp/app" ide sync > /dev/null
[ -f "$tmp/app/.classpath" ] || fail "ide sync wrote no .classpath"
[ -d "$tmp/app/.idea" ] || fail "ide sync wrote no .idea"

step "store link modes"
for mode in clone hardlink copy; do
    INGOT_STORE_LINK=$mode INGOT_HOME="$tmp/home-$mode" "$bin" -C "$tmp/app" fetch > /dev/null
done

step "store status, store prune"
expect "$("$bin" store status)" "store" "store status"
"$bin" store prune > /dev/null

step "outdated, update"
(cd "$tmp/repos/lib" && echo "class libSmoke2 {}" > src/main/java/libSmoke2.java && g add -A && g commit -qm two && g tag v1.1.0)
expect "$("$bin" -C "$tmp/app" outdated)" "1.1.0" "outdated"
expect "$("$bin" -C "$tmp/app" outdated --format json)" "ingot.outdated/1" "outdated --format json"
status=0
"$bin" -C "$tmp/app" outdated --exit-code > /dev/null || status=$?
[ "$status" = 3 ] || fail "outdated --exit-code exited with $status, expected 3"
"$bin" -C "$tmp/app" update example.com/smoke/lib > /dev/null
expect "$(cat "$tmp/app/ingot.lock")" "1.1.0" "update"
"$bin" -C "$tmp/app" lock --locked > /dev/null

step "sbom, licenses, licenses --policy"
expect "$("$bin" -C "$tmp/app" sbom)" '"bomFormat": "CycloneDX"' "sbom"
expect "$("$bin" -C "$tmp/app" sbom --format spdx --timestamp 2026-12-01T00:00:00Z)" '"spdxVersion": "SPDX-2.3"' "sbom --format spdx"
expect "$("$bin" -C "$tmp/app" licenses)" "PACKAGE" "licenses"
expect "$("$bin" -C "$tmp/app" licenses --json)" "ingot.licenses/1" "licenses --json"
printf 'allow = ["Apache-2.0", "MIT"]\n' > "$tmp/license-policy.toml"
status=0
"$bin" -C "$tmp/app" licenses --policy "$tmp/license-policy.toml" > /dev/null || status=$?
[ "$status" = 3 ] || fail "licenses --policy exited with $status, expected 3 (the fixtures declare no license)"

step "lsp initialize, didOpen, completion, hover, shutdown, exit"
frame() { printf 'Content-Length: %d\r\n\r\n%s' "$(printf '%s' "$1" | wc -c | tr -d ' ')" "$1"; }
uri="file://$tmp/app/ingot.toml"
doc='[package]\nname = \"app\"\n\n[dependencies]\n\"example.com/smoke/lib\" = { version = \"1.0.0\" }\n'
{
    frame '{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"processId":null,"rootUri":null,"capabilities":{}}}'
    frame '{"jsonrpc":"2.0","method":"initialized","params":{}}'
    frame '{"jsonrpc":"2.0","method":"textDocument/didOpen","params":{"textDocument":{"uri":"'"$uri"'","languageId":"toml","version":1,"text":"'"$doc"'"}}}'
    frame '{"jsonrpc":"2.0","id":3,"method":"textDocument/completion","params":{"textDocument":{"uri":"'"$uri"'"},"position":{"line":5,"character":0}}}'
    frame '{"jsonrpc":"2.0","id":4,"method":"textDocument/hover","params":{"textDocument":{"uri":"'"$uri"'"},"position":{"line":4,"character":3}}}'
    frame '{"jsonrpc":"2.0","method":"textDocument/didClose","params":{"textDocument":{"uri":"'"$uri"'"}}}'
    frame '{"jsonrpc":"2.0","id":2,"method":"shutdown"}'
    frame '{"jsonrpc":"2.0","method":"exit"}'
} > "$tmp/lsp.in"
status=0
"$bin" lsp --stdio < "$tmp/lsp.in" > "$tmp/lsp.out" 2>/dev/null || status=$?
[ "$status" = 0 ] || fail "lsp exited with $status after shutdown and exit"
out=$(cat "$tmp/lsp.out")
expect "$out" '"id": 1' "lsp initialize"
expect "$out" '"serverInfo"' "lsp initialize"
expect "$out" '"id": 3' "lsp completion"
expect "$out" '"id": 4' "lsp hover"
expect "$out" '"id": 2' "lsp shutdown"

step "build, build (no-op), run, package, test (standalone mode on a JDK)"
# The native binary hands these to a JVM with the jars in lib/ next to it and the JDK of
# JAVA_HOME or PATH (docs/native-image.md); the JVM launcher runs them itself.
mkdir -p "$tmp/standalone/src/main/java/smoke"
printf '[package]\nname = "standalone"\nmain = "smoke.Main"\n\n[dependencies]\n' > "$tmp/standalone/ingot.toml"
# The program prints its arguments, and says so if it inherited the hand-off's variables.
cat > "$tmp/standalone/src/main/java/smoke/Main.java" <<'JAVA'
package smoke;
public class Main {
    public static void main(String[] a) throws Exception {
        if (a.length == 2 && a[0].equals("sleep")) {
            // Records this process and its parent, then waits to be stopped.
            java.nio.file.Path tmp = java.nio.file.Path.of(a[1] + ".tmp");
            java.nio.file.Files.writeString(tmp, ProcessHandle.current().pid() + " "
                    + ProcessHandle.current().parent().map(ProcessHandle::pid).orElse(0L) + "\n");
            java.nio.file.Files.move(tmp, java.nio.file.Path.of(a[1]), java.nio.file.StandardCopyOption.ATOMIC_MOVE);
            Thread.sleep(600_000);
        }
        boolean leaked = System.getenv().keySet().stream().anyMatch(k -> k.toUpperCase().startsWith("INGOT_DELEGATED"));
        System.out.println("standalone " + String.join(",", a) + (leaked ? " leaked INGOT_DELEGATED" : ""));
        System.exit(a.length);
    }
}
JAVA
expect "$("$bin" -C "$tmp/standalone" build)" "compiled standalone (1 source)" "build"
[ -f "$tmp/standalone/build/libs/standalone.jar" ] || fail "build wrote no build/libs/standalone.jar"
expect "$("$bin" -C "$tmp/standalone" build --locked)" "standalone is up to date" "build (no-op)"
status=0
out=$("$bin" -C "$tmp/standalone" run -- a b 2>/dev/null) || status=$?
[ "$status" = 2 ] || fail "run exited with $status, expected the program's 2"
[ "$out" = "standalone a,b" ] || fail "run printed \"$out\", expected \"standalone a,b\""
# Arguments with spaces, quotes and backslashes reach the program unchanged (ING-66).
status=0
out=$("$bin" -C "$tmp/standalone" run -- 'two words' 'say "hi"' 'C:\dir\' 2>/dev/null) || status=$?
[ "$status" = 3 ] || fail "run with three arguments exited with $status, expected 3"
[ "$out" = 'standalone two words,say "hi",C:\dir\' ] || fail "run printed \"$out\", expected the arguments unchanged"
expect "$("$bin" -C "$tmp/standalone" package)" "wrote build/dist/standalone.jar" "package"
expect "$("$bin" -C "$tmp/standalone" test)" "no tests" "test"

step "SIGTERM during a standalone command leaves no JVM behind (ING-66)"
# The program records its own process id and its parent's (the JVM that ingot started, or
# ingot itself on the JVM launcher), then sleeps; ingot is stopped as a terminal or a CI
# runner would stop it, and both processes must end.
pids="$tmp/run.pids"
"$bin" -C "$tmp/standalone" run -- sleep "$pids" >/dev/null 2>&1 &
ingot=$!
i=0
while [ ! -s "$pids" ]; do
    i=$((i + 1)); [ "$i" -le 600 ] || { kill -KILL "$ingot" 2>/dev/null; fail "the program of ingot run never started"; }
    sleep 0.1
done
kill -TERM "$ingot"
wait "$ingot" || true
read -r program parent < "$pids"
i=0
while kill -0 "$program" 2>/dev/null || kill -0 "$parent" 2>/dev/null; do
    i=$((i + 1))
    if [ "$i" -gt 100 ]; then
        kill -KILL "$program" "$parent" 2>/dev/null || true
        fail "processes $program and $parent outlived ingot after SIGTERM"
    fi
    sleep 0.1
done

step "api-diff, release (ING-51, on a JDK like the standalone build)"
# Both build the versions they compare, so the native binary hands them to the same JVM.
d="$tmp/released"
mkdir -p "$d/src/main/java/smoke"
printf '[package]\nname = "released"\n\n[dependencies]\n' > "$d/ingot.toml"
printf 'build/\n' > "$d/.gitignore"
printf 'package smoke;\npublic class Api { public void kept() {} public void dropped() {} }\n' > "$d/src/main/java/smoke/Api.java"
"$bin" -C "$d" lock >/dev/null
(cd "$d" && g init -q -b main && g config user.name smoke && g config user.email smoke@example.com \
    && g add -A && g commit -qm v1 && g tag -a v1.0.0 -m v1.0.0)
printf 'package smoke;\npublic class Api { public void kept() {} }\n' > "$d/src/main/java/smoke/Api.java"
(cd "$d" && g commit -qam "drop a method")
expect "$("$bin" -C "$d" api-diff v1.0.0 HEAD 2>/dev/null)" "method-removed" "api-diff"
expect "$("$bin" -C "$d" api-diff v1.0.0 HEAD --json 2>/dev/null)" '"schema": "ingot.api-diff/1"' "api-diff --json"
status=0
"$bin" -C "$d" release minor >/dev/null 2>&1 || status=$?
[ "$status" = 1 ] || fail "release minor after a removal exited with $status, expected 1 (refused)"
expect "$("$bin" -C "$d" release --yes 2>/dev/null)" "created annotated tag v2.0.0" "release --yes"

step "ok"
