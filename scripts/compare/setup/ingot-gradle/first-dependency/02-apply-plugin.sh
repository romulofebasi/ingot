# shellcheck shell=sh
# step: Apply the Ingot settings plugin in settings.gradle.kts
# kind: edit
cat > settings.gradle.kts <<EOF
pluginManagement {
    repositories {
        maven { url = uri("$PLUGIN_REPO_URL") }
    }
}

plugins {
    id("br.com.febasi.ingot") version "$INGOT_VERSION"
}

rootProject.name = "app"
EOF
