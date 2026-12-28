#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
compiler=${COMPILER:-2.5.0}
consumer=(-p integration -Pcompiler="$compiler" -Pfallback=false -Pminimal=true)
python3 integration/gradle_preflight.py . "${consumer[@]}"
./gradlew "${consumer[@]}" :app:closedClasspath
root="$PWD/integration/app/build/closed"
python3 integration/closed_bytecode.py "$root"
output="$PWD/build/closed"
mkdir -p "$output"
jar --create --file "$output/entry.jar" -C "$root" ReflektBootstrap.class
program=("$output/entry.jar" "$root"/*.jar)
classpath=$(IFS=:; echo "${program[*]}")
verify_application() {
    local log=$1
    shift
    "$@" | tee "$log"
    grep -Fxq "Application paths OK" "$log"
    grep -Fxq "Package queries OK" "$log"
    grep -Fxq "Linked registry OK" "$log"
}

case "$1" in
    native)
        native-image -Ob -J-Xmx4g -cp "$classpath" -o "$output/app" ReflektBootstrap
        verify_application "$output/native.log" "$output/app"
        python3 integration/closed_sizes.py native "$compiler" "${program[@]}"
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
        verify_application "$output/shrunk.log" java -Xverify:all -cp "$output/shrunk.jar" ReflektBootstrap
        wc -c "$output/shrunk.jar"
        min_api=26
        "${r8[@]}" --min-api "$min_api" --pg-map-output "$output/mapping.txt" --lib "$sdk/platforms/android-36/android.jar" --output "$output/app.zip" "${program[@]}" \
            2>&1 | tee "$output/dex.log"
        if grep -Ei 'malformed kotlin\.metadata|error occurred when parsing kotlin metadata' "$output/dex.log"; then
            echo "R8 cannot read the Kotlin metadata in the closed fixture" >&2
            exit 1
        fi
        # R8 can move a newer method into a synthetic bridge without backporting it.
        java -cp "$jar" com.android.tools.r8.Disassemble "$output/app.zip" > "$output/dex.dump"
        grep -Fq 'Package queries OK' "$output/dex.dump"
        if (( min_api < 31 )) && grep -F 'Ljava/lang/Class;getPackageName()Ljava/lang/String;' "$output/dex.dump"; then
            echo "Class.getPackageName() requires Android API 31, min API is $min_api" >&2
            exit 1
        fi
        python3 integration/closed_sizes.py android "$compiler" "${program[@]}" --r8 "$version" --min-api "$min_api"
        ;;
    *) exit 2 ;;
esac
