# shellcheck shell=sh
. "$(dirname "$0")/../../lib.sh"
consumer="$WORKSPACE/consumer"
mkdir -p "$consumer"
printf '[package]\nname = "consumer"\n\n[dependencies]\n"%s/acme/lib-r" = "1.0.0"\n' "$GIT_HOST" > "$consumer/ingot.toml"
"$INGOT" -C "$consumer" resolve | grep -q "lib-r 1.0.0"
