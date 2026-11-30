# shellcheck shell=sh
# step: Add the package coordinate to pom.xml
# kind: edit
cat > pom.xml <<EOF
<?xml version="1.0" encoding="UTF-8"?>
<project xmlns="http://maven.apache.org/POM/4.0.0">
  <modelVersion>4.0.0</modelVersion>
  <groupId>com.example.app</groupId>
  <artifactId>app</artifactId>
  <version>1.0.0</version>
  <properties>
    <maven.compiler.release>25</maven.compiler.release>
    <project.build.sourceEncoding>UTF-8</project.build.sourceEncoding>
  </properties>
  <dependencies>
    <dependency>
      <groupId>$GIT_HOST.acme</groupId>
      <artifactId>lib-a</artifactId>
      <version>1.0.0</version>
    </dependency>
  </dependencies>
</project>
EOF
