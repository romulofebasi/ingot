# shellcheck shell=sh
. "$(dirname "$0")/../../lib.sh"
mvn39 compile
rm -rf target .ingot
mvn4 compile
test -f ingot.lock
