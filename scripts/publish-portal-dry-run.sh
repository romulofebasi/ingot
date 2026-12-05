#!/bin/sh
#
# publish-portal-dry-run.sh. Runs the Plugin Portal publish of the release
# (`:ingot-gradle-plugin:publishStagedPlugin`, ING-84) against a local stand-in for the Portal
# that records the request and refuses it, so nothing is published (RELEASING.md). Passes when
# the request names the plugin id and version and carries the SHA-256 of every staged plugin
# jar, the POM and their signatures: the Portal receives the staged bytes, not a rebuild.
#
# Reads build/staging/repository, from scripts/publish-stage.sh, the repository the task
# publishes. Needs python3; no credentials.
set -eu
cd "$(git rev-parse --show-toplevel)"

say() { echo "publish-portal-dry-run: $*"; }
fail() { echo "publish-portal-dry-run: $*" >&2; exit 1; }
[ "$#" = 0 ] || { echo "usage: scripts/publish-portal-dry-run.sh" >&2; exit 2; }

repo=build/staging/repository

version=$(sed -n 's/^version=//p' gradle.properties)
dir="$repo/br/com/febasi/ingot/ingot-gradle-plugin/$version"
[ -f "$dir/ingot-gradle-plugin-$version.jar" ] || fail "no staged plugin in $dir; run scripts/publish-stage.sh first"

tmp=$(mktemp -d)
pid=""
cleanup() {
    [ -z "$pid" ] || kill "$pid" 2>/dev/null || true
    rm -rf "$tmp"
}
trap cleanup EXIT INT TERM

# The stand-in answers every request with 500 after writing its body to request.json.
cat > "$tmp/portal.py" <<'EOF'
import http.server, sys
class Portal(http.server.BaseHTTPRequestHandler):
    def do_POST(self):
        body = self.rfile.read(int(self.headers.get("Content-Length") or 0))
        with open(sys.argv[1], "ab") as f:
            f.write(body)
        self.send_response(500)
        self.end_headers()
    do_GET = do_PUT = do_POST
    def log_message(self, *args):
        pass
server = http.server.HTTPServer(("127.0.0.1", 0), Portal)
with open(sys.argv[2], "w") as f:
    f.write(str(server.server_port))
server.serve_forever()
EOF
python3 -I "$tmp/portal.py" "$tmp/request.json" "$tmp/port" &
pid=$!
i=0
until [ -s "$tmp/port" ]; do
    i=$((i + 1))
    [ "$i" -le 50 ] || fail "the stand-in Portal did not start"
    sleep 0.1
done
url="http://127.0.0.1:$(cat "$tmp/port")"

say "publishing the staged plugin $version to the stand-in Portal at $url"
if GRADLE_PORTAL_URL="$url" GRADLE_PUBLISH_KEY=dry-run GRADLE_PUBLISH_SECRET=dry-run \
    ./gradlew --no-configuration-cache -q :ingot-gradle-plugin:publishStagedPlugin > "$tmp/gradle.log" 2>&1; then
    fail "the stand-in Portal refuses every request, yet publishStagedPlugin succeeded"
fi
[ -s "$tmp/request.json" ] || { cat "$tmp/gradle.log" >&2; fail "publishStagedPlugin sent no request"; }

# Every staged plugin file the Portal takes, by the type the request names it with.
expected="$tmp/expected"
: > "$expected"
for f in "$dir"/ingot-gradle-plugin-"$version"*; do
    name=${f##*/}
    rest=${name#ingot-gradle-plugin-"$version"}
    case "$rest" in
        *.md5 | *.sha1 | *.sha256 | *.sha512) continue ;;
        -*) classifier=${rest%%.*}; classifier=${classifier#-}; type=${rest#*.}:$classifier ;;
        .*) type=${rest#.} ;;
    esac
    hash=$(python3 -I -c 'import hashlib, sys; print(hashlib.sha256(open(sys.argv[1], "rb").read()).hexdigest())' "$f")
    echo "$type $hash" >> "$expected"
done

python3 -I - "$tmp/request.json" "$expected" "$version" <<'EOF'
import json, sys
request = json.load(open(sys.argv[1]))
expected = dict(line.split() for line in open(sys.argv[2]))
version = sys.argv[3]
problems = []
if request.get("pluginId") != "br.com.febasi.ingot":
    problems.append(f"plugin id {request.get('pluginId')!r}")
if request.get("pluginVersion") != version:
    problems.append(f"plugin version {request.get('pluginVersion')!r}, expected {version}")
coordinates = request.get("mavenCoordinates", {})
if (coordinates.get("groupId"), coordinates.get("artifactId"), coordinates.get("version")) != ("br.com.febasi.ingot", "ingot-gradle-plugin", version):
    problems.append(f"maven coordinates {coordinates}")
sent = {a["type"]: a["hash"] for a in request.get("artifacts", [])}
for kind in ("jar", "jar:sources", "jar:javadoc", "pom", "jar.asc", "pom.asc"):
    if kind not in sent:
        problems.append(f"no {kind} in the request")
for kind, digest in sent.items():
    if expected.get(kind) != digest:
        problems.append(f"{kind}: sent {digest}, staged {expected.get(kind)}")
for p in problems:
    print(f"publish-portal-dry-run: {p}", file=sys.stderr)
sys.exit(1 if problems else 0)
EOF
say "the Portal request carries the staged plugin bytes ($(wc -l < "$expected" | tr -d ' ') files)"
