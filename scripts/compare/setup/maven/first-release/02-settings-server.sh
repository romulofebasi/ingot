# shellcheck shell=sh
# step: Store the token in ~/.m2/settings.xml
# kind: edit
mkdir -p "$HOME/.m2"
cat > "$HOME/.m2/settings.xml" <<EOF
<settings>
  <servers>
    <server>
      <id>github</id>
      <username>developer</username>
      <password>$TOKEN</password>
    </server>
  </servers>
</settings>
EOF
