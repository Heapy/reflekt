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
        r8=(java -Xmx2g -cp "$sdk/build-tools/36.0.0/lib/d8.jar" com.android.tools.r8.R8 --release --pg-conf integration/closed.pro)
        "${r8[@]}" --classfile --lib "$JAVA_HOME" --output "$output/shrunk.jar" "${program[@]}"
        java -cp "$output/shrunk.jar" ReflektBootstrap | grep -Fx "Linked registry OK"
        "${r8[@]}" --min-api 26 --lib "$sdk/platforms/android-36/android.jar" --output "$output/app.zip" "${program[@]}"
        unzip -l "$output/app.zip" | grep 'classes.dex'
        ;;
    *) exit 2 ;;
esac
