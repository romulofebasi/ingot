# shellcheck shell=sh
. "$(dirname "$0")/../../lib.sh"
git ls-remote --tags origin | grep -q "refs/tags/v1.0.0$"
