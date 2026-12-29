#!/usr/bin/env bash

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

verify_runtime_compatibility() {
    local folder=$1 version=$2
    if ./gradlew -p "$folder" -Pcompiler="$version" -PbadFormat :probe:compileKotlin >"$folder/format.log" 2>&1; then
        echo "The compiler accepted an incompatible index format" >&2
        return 1
    fi
    verify_compiler_diagnostic "$folder/format.log" \
        '^e: Reflekt index format mismatch in compile classpath[.] Expected [0-9]+, found -1[.]' || return 1
    # Core has the correct format, but the selected standard adapter lacks a required bridge.
    if ./gradlew -p "$folder" -Pcompiler="$version" -PmissingAdapter :probe:compileKotlin >"$folder/adapter.log" 2>&1; then
        echo "The compiler accepted a missing runtime adapter" >&2
        return 1
    fi
    verify_compiler_diagnostic "$folder/adapter.log" '^e: Reflekt runtime mismatch[.].*indexedContextParameters[.]' || return 1
    if ./gradlew -p "$folder" -Pcompiler="$version" -PambiguousParent :probe:compileKotlin >"$folder/parents.log" 2>&1; then
        echo "The compiler accepted an ambiguous runtime helper" >&2
        return 1
    fi
    verify_compiler_diagnostic "$folder/parents.log" \
        '^e: Reflekt runtime mismatch[.] Missing or ambiguous function io[.]heapy[.]reflekt[.]types[.]linkedSuperclasses[.]'
}
