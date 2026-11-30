# shellcheck shell=sh
# step: Clone its dependency at the version it needs (includeBuild does not follow it)
# kind: command
git clone --quiet --branch v1.0.0 "https://$GIT_HOST/acme/lib-b.git" ../lib-b
