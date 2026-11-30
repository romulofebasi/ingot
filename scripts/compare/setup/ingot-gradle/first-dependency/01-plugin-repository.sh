# shellcheck shell=sh
# step: Tell Gradle where the plugin is (only until it is on the Plugin Portal)
# kind: edit
cat > settings.gradle.kts <<EOF
pluginManagement {
    repositories {
        maven { url = uri("$PLUGIN_REPO_URL") }
    }
}

rootProject.name = "app"
EOF
