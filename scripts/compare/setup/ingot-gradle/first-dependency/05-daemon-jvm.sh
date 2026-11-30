# shellcheck shell=sh
# step: Pin the Gradle daemon to JDK 25, which the plugin needs (docs/gradle-plugin.md)
# kind: edit
# docs/gradle-plugin.md says to run `gradle updateDaemonJvm --jvm-version=25`. In Gradle 9.9
# that task fails unless the build also configures a toolchain download repository (the
# foojay resolver plugin, from the Plugin Portal). Writing the criteria file by hand works
# without one, as long as a JDK 25 is installed: Gradle then picks a local JDK.
mkdir -p gradle
printf 'toolchainVersion=25\n' > gradle/gradle-daemon-jvm.properties
