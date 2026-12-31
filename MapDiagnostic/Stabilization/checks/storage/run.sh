#!/usr/bin/env bash
# Run in a disposable checkout. All data goes under its build directory.
set -euo pipefail
probe="$PWD/MapDiagnostic/Stabilization/checks/storage"
: "${JAVA8_HOME:?Set JAVA8_HOME to a Java 8 JDK. Keep JAVA_HOME for Gradle.}"
runner="$JAVA8_HOME/bin/java"
"$runner" -version 2>&1 | grep -q 'version "1.8\.'
mkdir -p build/diagnostic
out=$(mktemp -d "$PWD/build/diagnostic/regions.XXXXXXXX")
echo "Scratch directory: $out"
./gradlew --no-configuration-cache -I "$probe/cp.gradle" auditClasspath "$@"
classpath=$(cat build/audit-cp)
javac --release 8 -proc:none -encoding UTF-8 -cp "$classpath" -d "$out/classes" "$probe/"*.java
javac --release 8 -proc:none -encoding UTF-8 -cp "$classpath" -d "$out/folders" "$probe/folders/"*.java
common=(-ea -Xms64m -Xmx128m -XX:+UseParallelGC -Djava.awt.headless=true)
runStorage() {
    "$runner" "${common[@]}" -cp "$out/classes:$classpath" WayFarMap.client.map.Durability "$@"
}
for part in png dat light time; do
    dir="$out/$part"
    mkdir "$dir"
    runStorage "$dir" init
    result=0
    runStorage "$dir" crash "$part" || result=$?
    test "$result" -eq 86 && test -f "$dir/r.0.0.png.pending" || exit 1
    runStorage "$dir" verify "$part"
done
dir="$out/denied"
mkdir "$dir"
runStorage "$dir" init
chmod 500 "$dir"
trap 'chmod 700 "$dir"' EXIT
runStorage "$dir" denied
chmod 700 "$dir"
trap - EXIT
mkdir "$out/stress"
runStorage "$out/stress" stress
"$runner" "${common[@]}" -cp "$out/classes:$classpath" WayFarMap.client.map.NoSpace "$out"
"$runner" "${common[@]}" -cp "$out/folders:$classpath" WayFarMap.client.map.FolderProbe "$out"
for n in 1 2 3; do
    mkdir "$out/out$n"
    runStorage "$out/out$n" export
    (cd "$out" && "$runner" -ea -Xms128m -Xmx256m -XX:+UseParallelGC -Djava.awt.headless=true \
        -cp "$out/classes:$classpath" WayFarMap.client.map.Perf)
done
if [[ -n ${MASTER_CHECKOUT:-} && -n ${BEFORE_CHECKOUT:-} ]]; then
    for other in "$MASTER_CHECKOUT" "$BEFORE_CHECKOUT"; do
        (cd "$other" && ./gradlew --no-configuration-cache -I "$probe/cp.gradle" auditClasspath "$@")
    done
    for item in DataCompat iso.Compat3; do
        dir="$out/$item"
        mkdir "$dir"
        verifyGeneration() {
            local path=$1 cp
            shift
            cp=$(cat "$path/build/audit-cp")
            echo "$item $path $*"
            javac --release 8 -proc:none -encoding UTF-8 -cp "$cp" -d "$dir" "$probe/${item##*.}.java"
            "$runner" "${common[@]}" -cp "$dir:$cp" "WayFarMap.client.map.$item" "$dir" "$@"
        }
        verifyGeneration "$MASTER_CHECKOUT" 0 1
        verifyGeneration "$PWD" 1 2
        verifyGeneration "$PWD" 2
        verifyGeneration "$MASTER_CHECKOUT" 2 3
        verifyGeneration "$BEFORE_CHECKOUT" 3 4
        verifyGeneration "$PWD" 4 5
        verifyGeneration "$MASTER_CHECKOUT" 5
    done
fi
