#!/usr/bin/env bash
# Run only in a new disposable directory with the layout documented in README.md.
set -euo pipefail
cd "$(dirname "$0")"
: "${JAVA8_HOME:?Set JAVA8_HOME to a Java 8 JDK}"
test -f ../audit/build/audit-cp
test -f ../ref/build/audit-cp
test "$(git -C ../ref rev-parse HEAD)" = e5c7dab91eaa888d6c2a2e8705182836ceaef1ef
test ! -e candidate
test ! -e legacy
git clone --no-hardlinks ../audit candidate
git clone --no-hardlinks ../ref legacy
for clone in candidate legacy; do
    c="$clone/src/main/java/WayFarMap/client"
    test ! -e "$c/WorldRoundTrip.java"
    cp WorldRoundTrip.java "$c/"
    sed -i 's/Perf.tickEnd();/Perf.tickEnd(); WorldRoundTrip.tick();/' "$c/PerfTicks.java"
    grep -Fq 'WorldRoundTrip.tick()' "$c/PerfTicks.java"
    mkdir "$clone-probe"
    if test "$clone" = candidate; then p=../audit; else p=../ref; fi
    javac --release 8 -nowarn -proc:none -cp "$(cat "$p/build/audit-cp"):$(cat "$p/build/audit-compile")" \
        -d "$clone-probe" WorldRoundTrip.java
done
python3 profile.py init
bash blocks.sh
