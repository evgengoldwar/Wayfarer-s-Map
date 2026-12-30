#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
java8="${JAVA8_HOME:?Set JAVA8_HOME to JDK 8}/bin/java"
for side in ref audit; do
    cpPath=$(cat "../$side/build/audit-cp")
    javac --release 8 -nowarn -proc:none -cp "$cpPath" -d "$side-blocks" WorldBlocks.java
    for folder in ../metaref candidate legacy; do
        probe="$folder/run/client/wayfarmap/singleplayer/wfall/player-31c4910d-9b69-4725-8969-9ed53ac8a7dc/dim0"
        test -f "$probe/blocks/r.3.3.wfb" || continue
        echo "profile=$folder code=$side"
        "$java8" -ea -Xmx128m -Djava.awt.headless=true -cp "$side-blocks:$cpPath" WayFarMap.client.map.iso.WorldBlocks "$probe"
    done
done
