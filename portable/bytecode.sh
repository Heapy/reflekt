#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
file=portable/consumer/build/classes/kotlin/jvm/main/sample/ServicesKt.class
code=$(javap -c -p "$file")
test "$(grep -c 'CatalogKt.generatedSelection:' <<<"$code")" -eq 2
if grep -E 'Catalog\.(subtypesOf|annotatedWith):' <<<"$code"; then exit 1; fi
