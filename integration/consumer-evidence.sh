#!/usr/bin/env bash

# Full can pollute a generic field and can box a nullable result containing null.
check_value_storage() {
    local name=$1 log=$2 count=${3:-1} expected='Id 7 null Id(value=0) 10'
    local nested='5 1 ok 1'
    if [[ $name == oracle ]]; then
        expected='Integer ClassCastException Label 0 10'
        case "$version" in
            2.4.21) nested='rejected(null) 0 ok 1' ;;
            2.5.0) nested='rejected(null) 0 KotlinReflectionInternalError 0' ;;
            *) return 1 ;;
        esac
    fi
    test "$(grep -c '^projected-storage ' "$log")" -eq "$count"
    test "$(grep -Fxc "projected-storage $expected" "$log")" -eq "$count"
    test "$(grep -c '^projected-nested ' "$log")" -eq "$count"
    test "$(grep -Fxc "projected-nested $nested" "$log")" -eq "$count"
}

# Run the installed application unchanged on the second JVM. A successful process and
# the complete output are both required, even when the last case precedes a failure.
run_scenarios() {
    local folder=$1 name=$2 classpath=$3
    "$REFLEKT_CONVERSION_JAVA" -cp "$classpath" cases.ScenariosKt > "$folder/jvm-$name.log"
    check_value_storage "$name" "$folder/jvm-$name.log"
    grep '^case ' "$folder/jvm-$name.log" > "$folder/jvm-$name.txt"
}

compare_scenarios() {
    local folder=$1 version=$2 name=$3
    local probe="$folder/probe/build/install/probe/lib/*"
    local full="$folder/oracle/build/install/oracle/lib/kotlin-reflect-$version.jar"
    test -s "$full"
    run_scenarios "$folder" "$name" "$probe"
    diff -u "$folder/jvm-oracle.txt" "$folder/jvm-$name.txt"
    run_scenarios "$folder" "$name-full" "$probe:$full"
    diff -u "$folder/jvm-oracle.txt" "$folder/jvm-$name-full.txt"
}

# Compare observable results and the packaged providers, independent of bytecode timestamps.
consumer_snapshot() {
    local folder=$1 module providers
    grep -E '^(handlers|payload|properties|annotation|markers)=' "$folder/output.log"
    for module in app lib; do
        cat "$folder/$module/build/reflekt/main/META-INF/services/io.heapy.reflekt.index.ReflektIndex"
        shasum -a 256 "$folder/$module/build/reflekt/main/io/heapy/reflekt/generated/"*/*.class
        providers=$(find "$folder/$module/build/classes/kotlin/main" -name 'ReflektIndex_*.class' -type f \
            -exec shasum -a 256 '{}' + | LC_ALL=C sort)
        # A nested registration lambda can survive removal of its provider.
        if ! grep -Eq '/ReflektIndex_[^/$]+[.]class$' <<<"$providers"; then
            echo "Missing generated provider for $module" >&2
            return 1
        fi
        printf '%s\n' "$providers"
    done
}

verify_compiler_diagnostic() {
    local log=$1 message=$2
    if grep -Ei 'Internal compiler error|BackendException|IrGenerationExtensionException|Exception in thread|Exception while analyzing|^exception:|^e: .*Exception:|^e: .*Error:' "$log"; then
        return 1
    fi
    grep -E "$message" "$log"
}

reject_runtime() {
    local folder=$1 version=$2 change=$3 name=$4 reason=$5
    if ./gradlew -p "$folder" -Pcompiler="$version" -P"$change" :probe:compileKotlin >"$folder/$name.log" 2>&1; then
        echo "The compiler accepted $change" >&2
        return 1
    fi
    verify_compiler_diagnostic "$folder/$name.log" "^e: Reflekt ${reason}[.]"
}

verify_runtime_compatibility() {
    local folder=$1 version=$2
    reject_runtime "$folder" "$version" badFormat format \
        'index format mismatch in compile classpath[.] Expected [0-9]+, found -1' || return 1
    reject_runtime "$folder" "$version" missingAdapter adapter \
        'runtime mismatch[.].*indexedContextParameters' || return 1
    reject_runtime "$folder" "$version" ambiguousParent parents \
        'runtime mismatch[.] Missing or ambiguous function io[.]heapy[.]reflekt[.]types[.]linkedSuperclasses' || return 1
    reject_runtime "$folder" "$version" incompatibleIndex=index sink \
        'runtime mismatch[.] Incompatible method IndexSink[.]addType' || return 1
    reject_runtime "$folder" "$version" incompatibleIndex=metadata builder \
        'runtime mismatch[.] Incompatible method MetadataBuilder[.]plainParameter'
}

adapter_project() {
    local folder=$1
    mkdir -p "$folder/app/src/main/kotlin" "$folder/library/src/main/kotlin"
    cp integration/gradle.properties "$folder/"
    sed '/^rootProject.name/,$d' integration/settings.gradle.kts > "$folder/settings.gradle.kts"
    echo 'include("app", "library")' >> "$folder/settings.gradle.kts"
    cat > "$folder/build.gradle.kts" <<'GRADLE'
plugins {
    kotlin("jvm") apply false
    id("io.heapy.reflekt") apply false
}
GRADLE
}

verify_recompiled() {
    local folder=$1
    shift
    local reports=("$folder"/build/reports/kotlin-build/*.txt)
    local report=${reports[${#reports[@]}-1]} changed expected
    [[ "$report" -nt "$folder/started" ]] || { echo "Missing fresh Kotlin build report" >&2; exit 1; }
    changed=$(sed -nE 's@^ *([^/]+)/src/(main/kotlin|catalog)/([^ ]+) <-.*@\1/\3@p' "$report" | sort -u)
    expected=$(printf '%s.kt\n' "$@" | sort -u)
    if [[ "$changed" != "$expected" ]] || grep -Fq 'Non-incremental compilation' "$report"; then
        echo "Expected only $* to recompile. See $report" >&2
        grep -E ' <-|incremental compilation' "$report" >&2 || true
        exit 1
    fi
}

# The queries are unchanged. Only the dependency and the sources that emit the broken link may be dirty.
verify_broken_link() {
    local folder=$1 version=$2 change=$3 reason=$4 lane log
    local args=(-p "$folder" -Pcompiler="$version" -Pkotlin.incremental=true --no-build-cache --console=plain)
    shift 4
    while [[ "$1" == -P* ]]; do args+=("$1"); shift; done
    local tasks=(:app:compileKotlin)
    for lane in incremental clean; do
        log="$folder/$change-$lane.log"
        if [[ "$lane" = clean ]]; then tasks=(:app:clean :library:clean :app:compileKotlin); fi
        touch "$folder/started"
        if ./gradlew "${args[@]}" "${tasks[@]}" > "$log" 2>&1; then
            echo "Accepted incompatible $change in $lane build" >&2
            return 1
        fi
        verify_compiler_diagnostic "$log" "^e: Reflekt runtime mismatch[.] ${reason}[.]" || return 1
        if [[ "$lane" = incremental ]]; then verify_recompiled "$folder" "$@" || return 1; fi
    done
}
