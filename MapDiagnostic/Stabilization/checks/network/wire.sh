#!/usr/bin/env bash
# Run from the repository root. Read old source files from Git objects without modifying either branch.
set -euo pipefail

probe=MapDiagnostic/Stabilization/checks/network
out=build/diagnostic/protocol
./gradlew --no-configuration-cache -I "$probe/network.gradle" networkCodecPath "$@"
classpath=$(cat "$out/classpath")
runtime=$(cat "$out/java")
javac -encoding UTF-8 --release 8 -proc:none -cp "$classpath" -d "$out/runner" "$probe/WireCompat.java"

variants=(e5c7dab91eaa888d6c2a2e8705182836ceaef1ef bde7837fcd4d553e7860e2b4f7c9efff09408f1a current)
for variant in "${variants[@]}"; do
    if [[ "$variant" != current ]]; then
        mkdir -p "$out/$variant/src"
        for name in ShareNetwork ChunkRecord SharedWaypoint; do
            git show "$variant:src/main/java/WayFarMap/share/$name.java" > "$out/$variant/src/$name.java"
        done
        javac -encoding UTF-8 --release 8 -proc:none -cp "$classpath" -d "$out/$variant/classes" "$out/$variant/src/"*.java
    fi
    "$runtime" -ea -cp "$out/runner:$out/$variant/classes:$classpath" WayFarMap.share.WireCompat send "$out/$variant"
done
for receiver in "${variants[@]}"; do
    for sender in "${variants[@]}"; do
        "$runtime" -ea -cp "$out/runner:$out/$receiver/classes:$classpath" WayFarMap.share.WireCompat receive "$out/$sender" "$receiver"
    done
done
