# shellcheck shell=sh
# step: Store the user name and token in ~/.gradle/gradle.properties
# kind: edit
mkdir -p "$HOME/.gradle"
cat >> "$HOME/.gradle/gradle.properties" <<EOF
githubUsername=developer
githubPassword=$TOKEN
EOF
