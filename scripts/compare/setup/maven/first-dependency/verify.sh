# shellcheck shell=sh
. "$(dirname "$0")/../../lib.sh"
mvn39 compile
rm -rf target
mvn4 compile
