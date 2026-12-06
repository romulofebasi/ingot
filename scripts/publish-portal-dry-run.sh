#!/bin/sh
#
# publish-portal-dry-run.sh. Runs the Plugin Portal steps of the release
# (scripts/publish-portal.sh, ING-84) against a local stand-in for the Portal, so nothing is
# published (RELEASING.md):
#
# 1. refuse: the stand-in records the request of `publish` and refuses it with a reason that is
#    not a duplicate. The step must fail, and the request must name the plugin id, version and
#    Maven coordinates and carry the SHA-256 of every staged plugin jar, the POM, the module
#    file and their signatures: the Portal receives the staged bytes, not a rebuild.
# 2. duplicate: the stand-in answers that the version already exists, as the Portal does for a
#    version waiting for approval, which has no page yet. Both `publish` and `validate` must
#    pass, so a re-run of a release is safe.
#
# The duplicate reason is the stand-in's wording; scripts/publish-portal.sh matches "already
# exists", "already published" and "already been published".
#
# Reads build/staging/repository, from scripts/publish-stage.sh, the repository the task
# publishes. Needs python3 and curl; no credentials.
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
stop() {
    [ -z "$pid" ] || kill "$pid" 2>/dev/null || true
    pid=""
}
trap 'stop; rm -rf "$tmp"' EXIT INT TERM

# The stand-in: every GET (the plugin page) is 404; every POST is written to request.json and
# refused with the Portal's failure body, its reason set by the mode.
cat > "$tmp/portal.py" <<'EOF'
import http.server, json, sys
mode, record, port_file, version = sys.argv[1:5]
reasons = {
    "refuse": "Refused by the stand-in Portal of scripts/publish-portal-dry-run.sh",
    "duplicate": f"Plugin br.com.febasi.ingot version {version} already exists",
}
class Portal(http.server.BaseHTTPRequestHandler):
    def do_GET(self):
        self.send_response(404)
        self.end_headers()
    def do_POST(self):
        body = self.rfile.read(int(self.headers.get("Content-Length") or 0))
        with open(record, "ab") as f:
            f.write(body)
        answer = json.dumps({"failed": True, "errorMessage": reasons[mode]}).encode()
        self.send_response(200)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(answer)))
        self.end_headers()
        self.wfile.write(answer)
    def log_message(self, *args):
        pass
server = http.server.HTTPServer(("127.0.0.1", 0), Portal)
with open(port_file, "w") as f:
    f.write(str(server.server_port))
server.serve_forever()
EOF

# start <mode>: starts the stand-in and sets GRADLE_PORTAL_URL to it.
start() {
    stop
    rm -f "$tmp/port" "$tmp/request.json"
    python3 -I "$tmp/portal.py" "$1" "$tmp/request.json" "$tmp/port" "$version" &
    pid=$!
    i=0
    until [ -s "$tmp/port" ]; do
        i=$((i + 1))
        [ "$i" -le 50 ] || fail "the stand-in Portal did not start"
        sleep 0.1
    done
    GRADLE_PORTAL_URL="http://127.0.0.1:$(cat "$tmp/port")"
    export GRADLE_PORTAL_URL
}
export GRADLE_PUBLISH_KEY=dry-run GRADLE_PUBLISH_SECRET=dry-run

say "1. publish to a stand-in Portal that refuses the request"
start refuse
if sh scripts/publish-portal.sh publish > "$tmp/refuse.log" 2>&1; then
    cat "$tmp/refuse.log"
    fail "the stand-in Portal refused the request, yet the publish step passed"
fi
[ -s "$tmp/request.json" ] || { cat "$tmp/refuse.log" >&2; fail "publishStagedPlugin sent no request"; }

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
say "   refused, and the request carried the staged plugin bytes ($(wc -l < "$expected" | tr -d ' ') files)"

say "2. publish and validate against a stand-in Portal that already has the version"
start duplicate
for step in publish validate; do
    rm -f "$tmp/request.json"
    sh scripts/publish-portal.sh "$step" > "$tmp/duplicate.log" 2>&1 \
        || { cat "$tmp/duplicate.log" >&2; fail "$step failed on a version the Portal already has"; }
    [ -s "$tmp/request.json" ] || { cat "$tmp/duplicate.log" >&2; fail "$step sent no request"; }
    say "   $step passed: the Portal already has $version"
done
