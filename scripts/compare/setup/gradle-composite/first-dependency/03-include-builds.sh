# shellcheck shell=sh
# step: Include both checkouts in settings.gradle.kts
# kind: edit
cat > settings.gradle.kts <<EOF
rootProject.name = "app"

includeBuild("../lib-a")
includeBuild("../lib-b")
EOF
