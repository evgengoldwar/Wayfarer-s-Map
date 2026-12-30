#!/usr/bin/env bash
# ONLY disposable instrumented clones. Never point at a user game or regenerate a test world.
set -euo pipefail
cd "$(dirname "$0")"
: "${JAVA_HOME:?Set JAVA_HOME to your Gradle JDK}"
export PATH="$JAVA_HOME/bin:$PATH"
java8="${JAVA8_HOME:?Set JAVA8_HOME to JDK 8}/bin/java"
function launchCheckedWorld() {
    local clone=$1 name=$2 gen=$3
    echo "$(date -Iseconds) start $name"
    local status=0
    (cd "$clone"; timeout --kill-after=30s 240s ./gradlew --offline --console=plain --max-workers=4 runClient25) > "$name.log" 2>&1 || status=$?
    grep -F '[WORLD-CHECK]' "$name.log" || true
    if [[ $status != 0 ]] || ! grep -Fq "[WORLD-CHECK] PASS gen=$gen " "$name.log"; then
        tail -20 "$name.log"; exit 1
    fi
    if grep -Fq '[WORLD-CHECK] FAIL' "$name.log"; then exit 1; fi
    for target in candidate legacy; do
        cpPath=../audit/build/audit-cp
        if [[ "$target" == legacy ]]; then cpPath=../ref/build/audit-cp; fi
        "$java8" -ea -Xmx128m -Djava.awt.headless=true -cp "$target-probe:$(cat "$cpPath")" \
            WayFarMap.client.WorldRoundTrip "$clone/run/client" "$gen"
    done
    echo "$(date -Iseconds) finished $name"
}
case "${1:-first}" in
    first) launchCheckedWorld candidate initial 2 ;&
    second) python3 profile.py second; launchCheckedWorld candidate reopen 3 ;&
    legacy) python3 profile.py legacy; launchCheckedWorld legacy backwards 4; python3 profile.py verify ;;
    *) exit 2 ;;
esac
