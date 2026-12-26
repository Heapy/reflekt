#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
idea=${IDEA_HOME:?Set IDEA_HOME to an IntelliJ IDEA installation}
mkdir -p build/classes build/Reflekt/lib
javac --release 21 -proc:none -cp "$idea/lib/*" -d build/classes src/io/heapy/reflekt/idea/*.java
jar cf build/Reflekt/lib/reflekt-idea.jar -C build/classes . -C resources .
(cd build && zip -q -r Reflekt.zip Reflekt)
