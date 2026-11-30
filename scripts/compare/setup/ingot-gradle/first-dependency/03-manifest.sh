# shellcheck shell=sh
# step: Write ingot.toml with the dependency
# kind: edit
cat > ingot.toml <<EOF
[package]
name = "app"

[dependencies]
"$GIT_HOST/acme/lib-a" = "1.0.0"
EOF
