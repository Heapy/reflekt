#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
options=(--console=plain --configuration-cache --configuration-cache-problems=fail checkArchitecture :reflekt-compiler:apiJar)
./gradlew "$@" "${options[@]}"
log=build/architecture-cache.log
./gradlew "$@" "${options[@]}" | tee "$log"
grep -Fq 'Configuration cache entry reused.' "$log"
