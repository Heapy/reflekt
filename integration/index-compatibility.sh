#!/usr/bin/env bash
# A linked application must reject obsolete service descriptors in both classpath forms.
set -euo pipefail
cd "$(dirname "$0")/.."
version=${1:-2.5.0}
[[ "$version" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]] || exit 2
folder=build/legacy-service-$version
python3 integration/sync_consumer.py "$folder"
service=META-INF/services/io.heapy.reflekt.ReflektIndex
mkdir -p "$folder/minimal/legacy/META-INF/services"
echo 'old.Provider' > "$folder/minimal/legacy/$service"
jar cf "$folder/minimal/legacy.jar" -C "$folder/minimal/legacy" .
echo 'dependencies { runtimeOnly(files(providers.gradleProperty("legacy").get())) }' >> "$folder/minimal/build.gradle.kts"
module=$(cd "$folder/minimal" && pwd -P)
for source in legacy legacy.jar; do
    log="$folder/$source.log"
    if ./gradlew -p "$folder" -Pcompiler="$version" -Plegacy="$source" :minimal:compileReflektBootstrap \
            --console=plain --no-build-cache > "$log" 2>&1; then
        echo "Application linked with an unrecognized service in $source" >&2
        exit 1
    fi
    grep -F "Reflekt index format mismatch in $module/$source ($service)." "$log" || { tail -60 "$log"; exit 1; }
done
