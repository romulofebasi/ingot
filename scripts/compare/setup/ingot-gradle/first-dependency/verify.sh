# shellcheck shell=sh
. "$(dirname "$0")/../../lib.sh"
gradle compileJava
test -f ingot.lock
