# shellcheck shell=sh
# step: Clone the library at its release next to the project
# kind: command
git clone --quiet --branch v1.0.0 "https://$GIT_HOST/acme/lib-a.git" ../lib-a
