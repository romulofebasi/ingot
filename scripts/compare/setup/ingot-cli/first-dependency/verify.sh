# shellcheck shell=sh
. "$(dirname "$0")/../../lib.sh"
"$INGOT" lock --locked
"$INGOT" tree | grep -q lib-b
