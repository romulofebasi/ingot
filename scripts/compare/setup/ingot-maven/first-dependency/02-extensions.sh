# shellcheck shell=sh
# step: Register the core extension in .mvn/extensions.xml
# kind: edit
mkdir -p .mvn
cat > .mvn/extensions.xml <<EOF
<extensions>
  <extension>
    <groupId>br.com.febasi.ingot</groupId>
    <artifactId>ingot-maven-extension</artifactId>
    <version>$INGOT_VERSION</version>
  </extension>
</extensions>
EOF
