# shellcheck shell=sh
# step: Add the dependency to ingot.toml
# kind: edit
printf '"%s/acme/lib-a" = "1.0.0"\n' "$GIT_HOST" >> ingot.toml
