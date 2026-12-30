#!/usr/bin/env bash
# Run from the repository root in an X11 session. No Minecraft instance or local world is opened.
set -euo pipefail

probe=MapDiagnostic/Stabilization/checks/gl
out=build/diagnostic/gl
./gradlew --no-configuration-cache -I "$probe/gl.gradle" glProbePath "$@"
classpath=$(cat "$out/classpath")
runtime=$(cat "$out/java")
base=${GL_PROBE_BASE:-current}
sources=("$probe/FramebufferProbe.java" "$probe/FreeView.java")
if [[ "$base" != current ]]; then
    [[ "$base" =~ ^[[:xdigit:]]{7,40}$ ]] || { echo "Expected a commit SHA" >&2; exit 2; }
    mkdir -p "$out/$base/src"
    for name in OwnFramebuffer FreeShots; do
        git show "$base:src/main/java/WayFarMap/client/map/iso/$name.java" > "$out/$base/src/$name.java"
        sources+=("$out/$base/src/$name.java")
    done
fi
javac -encoding UTF-8 --release 8 -proc:none -cp "$classpath" -d "$out/$base/classes" "${sources[@]}"
result=0
for path in core ext; do
    "$runtime" -ea -Djava.awt.headless=true -Djava.library.path="$PWD/$out/native" \
        -cp "$out/$base/classes:$classpath" WayFarMap.client.map.iso.FramebufferProbe "$path" || result=1
done
exit "$result"
