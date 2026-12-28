#!/usr/bin/env bash
# Pass additional java executables after the fixture path to exercise the same binaries on other JDKs.
set -euo pipefail
folder=$1
shift
for vm in java "$@"; do
    version=$("$vm" -XshowSettings:properties -version 2>&1 | awk '/^ +java.specification.version = /{print $3}')
    [[ $version =~ ^[0-9]+$ ]]
    for lane in plain history; do
        "$vm" -cp "$folder/$lane/build/install/$lane/lib/*" shown.ShownKt > "$folder/shown-$lane.txt"
    done
    oracle="$folder/shown-plain.txt"
    grep -Fxq '@shown.Scalar("quoted")' "$oracle"
    if (( version < 19 )); then
        grep -Fxq '@shown.Outer$Plain(type=shown.Outer$Inside.class, mode=custom)' "$oracle"
        grep -Fxq 'enum calls 6' "$oracle"
    else
        grep -Fxq '@shown.Outer.Plain(type=shown.Outer.Inside.class, mode=ON)' "$oracle"
        grep -Fxq 'enum calls 0' "$oracle"
    fi
    diff -u "$oracle" "$folder/shown-history.txt"
    echo "Annotation text matches Full on JDK $version ($vm)"
done
