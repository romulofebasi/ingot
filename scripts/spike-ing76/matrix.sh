#!/bin/sh
#
# ING-76 spike (ADR-0031), not for main. Measures what the bridges need from the JDK.
#
# 1. Compiles the main sources of ingot-core alone and of each bridge module together with
#    ingot-core (the bridge jars embed it) against Java 21 and 17, separating:
#    - language errors: -source N against the JDK 25 API;
#    - API errors: --system <JDK N> with -source 25.
#    javac reports an unsupported language feature once per file, so count sites with grep.
# 2. Follows the class references of each bridge jar (jdeps) to say whether java.lang.classfile,
#    ScopedValue and the api-diff are reachable from the bridges.
#
# Run it on main, not on this branch: J25, J21 and J17 name JDK homes, OUT a scratch directory.
#   J25=... J21=... J17=... OUT=/tmp/ing76 sh scripts/spike-ing76/matrix.sh
set -eu
: "${J25:?JDK 25 home}" "${J21:?JDK 21 home}" "${J17:?JDK 17 home}" "${OUT:?scratch directory}"
here=$(cd "$(dirname "$0")" && pwd)
cd "$(git rev-parse --show-toplevel)"
mkdir -p "$OUT"

./gradlew -q --no-configuration-cache -I "$here/cp.init.gradle" -Ding76.out="$OUT" \
    :ingot-gradle-plugin:ing76PrintCp :ingot-maven-extension:ing76PrintCp :ingot-maven-resolver:ing76PrintCp

for m in ingot-core ingot-gradle-plugin ingot-maven-extension ingot-maven-resolver; do
    find ingot-core/src/main/java -name '*.java' > "$OUT/$m.src"
    cp=""
    if [ "$m" != ingot-core ]; then
        find "$m/src/main/java" -name '*.java' >> "$OUT/$m.src"
        # ingot-core compiles from source here, so its classes directory leaves the class path.
        cp=$(tr ':' '\n' < "$OUT/$m.cp" | grep -v '/classes/java/main$' | paste -sd: -)
    fi
    for n in 21 17; do
        eval "jn=\$J$n"
        "$J25/bin/javac" -source "$n" -target "$n" -nowarn -Xmaxerrs 10000 ${cp:+-cp "$cp"} \
            -d "$OUT/classes" @"$OUT/$m.src" > "$OUT/$m-lang$n.log" 2>&1 || true
        "$J25/bin/javac" --system "$jn" -source 25 -target 25 -nowarn -Xmaxerrs 10000 ${cp:+-cp "$cp"} \
            -d "$OUT/classes" @"$OUT/$m.src" > "$OUT/$m-api$n.log" 2>&1 || true
        printf '%-22s Java %s: language errors %s, API errors %s\n' "$m" "$n" \
            "$(grep -c ': error:' "$OUT/$m-lang$n.log" || true)" "$(grep -c ': error:' "$OUT/$m-api$n.log" || true)"
    done
    if [ "$m" != ingot-core ]; then
        rm -rf "$OUT/cls-$m"
        "$J25/bin/javac" --release 25 -nowarn -cp "$cp" -d "$OUT/cls-$m" @"$OUT/$m.src"
        "$J25/bin/jdeps" -verbose:class -filter:none "$OUT/cls-$m" 2>/dev/null \
            | grep '^   ' | grep -- ' -> ' | awk '{print $1, $3}' > "$OUT/$m.edges"
    fi
done

python3 -I "$here/reach.py" "$OUT/ingot-gradle-plugin.edges" br.com.febasi.ingot.gradle.
python3 -I "$here/reach.py" "$OUT/ingot-maven-extension.edges" br.com.febasi.ingot.maven.
