# shellcheck shell=sh
# step: Install the extension into ~/.m2 (only until it is on Maven Central)
# kind: command
# Stands in for ./gradlew :ingot-maven-extension:publishToMavenLocal in a checkout of Ingot.
mkdir -p "$HOME/.m2/repository/br/com/febasi/ingot"
cp -R "$EXTENSION_REPO/br/com/febasi/ingot/ingot-maven-extension" "$HOME/.m2/repository/br/com/febasi/ingot/"
