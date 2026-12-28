#!/usr/bin/env bash
# A linked application must reject obsolete service descriptors in both classpath forms.
set -euo pipefail
cd "$(dirname "$0")/.."
version=${1:-2.5.0}
[[ "$version" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]] || exit 2
contract=shared/io/heapy/reflekt/contract/IndexFormat.kt
current=$(sed -n 's/^ *const val VERSION = \([0-9][0-9]*\)$/\1/p' "$contract")
[[ "$current" =~ ^[0-9]+$ ]]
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
    grep -F "Reflekt index format mismatch in $module/$source ($service). Expected $current, found unversioned." "$log" || { tail -60 "$log"; exit 1; }
done

# Feed a real named provider to IndexTask. Format errors must stop directory generation
# even when the class implements the current interface and reports the current version.
provider=ReflektIndex_0123456789abcdef01234567
src="$folder/minimal/src/main/kotlin"
mkdir -p "$folder/empty"
cat >> "$folder/minimal/build.gradle.kts" <<'GRADLE'
tasks.register<JavaExec>("verifyDirectory") {
    classpath = sourceSets.main.get().runtimeClasspath
    mainClass = "frozen.DirectoryCaseKt"
}
GRADLE
directory_case() {
    local versionTag=$1
    cat > "$src/DirectoryCase.kt" <<KOTLIN
package frozen
import io.heapy.reflekt.index.*
import java.util.ServiceLoader

$versionTag
class $provider : ReflektIndex {
    override fun formatVersion() = $current
    override fun register(sink: IndexSink) = Unit
}

fun main() {
    val loaded = ServiceLoader.load(ReflektIndex::class.java).toList()
    check(loaded.isNotEmpty())
    check(loaded.all { it is ReflektDirectory && it.hasFixedNames() })
    val entries = loaded.filterIsInstance<ReflektDirectory>().flatMap { dir ->
        (0 until dir.size).map { dir.provider(it) }
    }
    check(entries.count { it is $provider } == 1)
    val dynamic = object : ReflektDirectory(0) {
        override fun formatVersion() = $current
        override fun file(name: String) = -1
        override fun provider(index: Int): ReflektIndex = error("no files")
    }
    check(!dynamic.hasFixedNames())
    println("Fixed and dynamic directory control passed")
}
KOTLIN
}

link() {
    ./gradlew -p "$folder" -Pcompiler="$version" -Plegacy=../empty --console=plain --no-build-cache "$@"
}
for actual in "$((current - 1))" "$((current + 1))" unversioned "$current"; do
    annotation="@ReflektIndexMetadata(format = $actual, names = \"\")"
    if [[ $actual == unversioned ]]; then annotation=''; fi
    directory_case "$annotation"
    log="$folder/provider-$actual.log"
    if [[ $actual == "$current" ]]; then
        link :minimal:verifyDirectory > "$log" 2>&1 || { tail -50 "$log"; exit 1; }
        grep -Fxq 'Fixed and dynamic directory control passed' "$log"
    else
        if link :minimal:indexReflekt > "$log" 2>&1; then
            echo "Linked a provider with format $actual" >&2
            exit 1
        fi
        grep -Fq '> Task :minimal:indexReflekt FAILED' "$log" &&
            grep -F "Reflekt index format mismatch in frozen/$provider. Expected $current, found $actual." "$log" ||
            { tail -50 "$log"; exit 1; }
    fi
done
