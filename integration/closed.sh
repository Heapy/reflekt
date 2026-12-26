#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
./gradlew -p integration -Pfallback=false -Pminimal=true :app:closedClasspath
root="$PWD/integration/app/build/closed"
output="$PWD/build/closed"
mkdir -p "$output"
jar --create --file "$output/entry.jar" -C "$root" ReflektBootstrap.class
program=("$output/entry.jar" "$root"/*.jar)
classpath=$(IFS=:; echo "${program[*]}")
case "$1" in
    native)
        native-image -Ob -J-Xmx4g -cp "$classpath" -o "$output/app" ReflektBootstrap
        "$output/app" | grep -Fx "Linked registry OK"
        ;;
    android)
        sdk=${ANDROID_HOME:?Set ANDROID_HOME to the Android SDK}
        # Build Tools 36 and 37 ship shrinkers that reject Kotlin 2.5 metadata.
        version=9.5.35
        sha256=2736a9475b3b9fb880580c2b81dc9daa837c871d3c01dff395249014adce666a
        jar="$output/r8-$version.jar"
        if [[ ! -f "$jar" ]]; then
            curl -fsSL --retry 3 "https://storage.googleapis.com/r8-releases/raw/$version/r8.jar" -o "$jar.tmp"
            mv "$jar.tmp" "$jar"
        fi
        printf '%s  %s\n' "$sha256" "$jar" | shasum -a 256 -c -
        r8=(java -Xmx2g -cp "$jar" com.android.tools.r8.R8 --release --pg-conf integration/closed.pro)
        "${r8[@]}" --classfile --lib "$JAVA_HOME" --output "$output/shrunk.jar" "${program[@]}"
        java -cp "$output/shrunk.jar" ReflektBootstrap | grep -Fx "Linked registry OK"
        "${r8[@]}" --min-api 26 --lib "$sdk/platforms/android-36/android.jar" --output "$output/app.zip" "${program[@]}" \
            2>&1 | tee "$output/dex.log"
        if grep -Ei 'malformed kotlin\.metadata|error occurred when parsing kotlin metadata' "$output/dex.log"; then
            echo "R8 cannot read the Kotlin metadata in the closed fixture" >&2
            exit 1
        fi
        unzip -l "$output/app.zip" | grep 'classes.dex'
        ;;
    *) exit 2 ;;
esac
