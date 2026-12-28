#!/usr/bin/env bash
# A single JVM compilation with only the Kotlin Gradle plugin.
set -euo pipefail
cd "$(dirname "$0")/../.."
export LC_ALL=C
for v in 2.4.21 2.5.0; do
    root="build/upstream-bridge-$v"
    src="$root/src/main/kotlin"
    mkdir -p "$src"
    echo 'rootProject.name = "annotation-holder"' > "$root/settings.gradle.kts"
    echo 'kotlin.build.report.output=file' > "$root/gradle.properties"
    echo 'kotlin.compiler.execution.strategy=in-process' >> "$root/gradle.properties"
    echo "plugins { kotlin(\"jvm\") version \"$v\" }" > "$root/build.gradle.kts"
    cat >> "$root/build.gradle.kts" <<'GRADLE'
repositories { mavenCentral() }
kotlin.compilerOptions.jvmDefault.set(org.jetbrains.kotlin.gradle.dsl.JvmDefaultMode.valueOf(property("mode").toString()))
GRADLE
    cat > "$src/Contract.kt" <<'KT'
package api
import kotlin.reflect.KClass
annotation class Box(val nested: Array<KClass<*>>)
interface Contract {
    @get:Box([Array<Byte>::class])
    val Int.label: Int get() = this
}
KT
    for mode in DISABLE ENABLE NO_COMPATIBILITY; do
        echo 'package api; class Other : Contract' > "$src/Other.kt"
        for state in clean ic; do
            tasks=(clean compileKotlin)
            if [[ $state == ic ]]; then
                echo '// edit' >> "$src/Other.kt"
                tasks=(compileKotlin)
            fi
            ./gradlew --max-workers=2 -p "$root" -Pmode="$mode" -Pkotlin.incremental=true --no-build-cache \
                --console=plain "${tasks[@]}" > "$root/$mode-$state.log" 2>&1 || { tail -18 "$root/$mode-$state.log"; exit 1; }
            cp "$root/build/classes/kotlin/main/api/Other.class" "$root/$mode-$state.class"
            javap -p -v "$root/$mode-$state.class" > "$root/$mode-$state.txt" 2>/dev/null
            reports=("$root"/build/reports/kotlin-build/*.txt)
            report=${reports[${#reports[@]}-1]}
            cp "$report" "$root/$mode-$state-report.txt"
            if [[ $state == ic ]]; then
                grep -q 'Other.kt <-' "$report"
                if grep -qE 'Contract.kt <-|Non-incremental compilation' "$report"; then exit 1; fi
            fi
            dump="$root/$mode-$state.txt"
            if [[ $mode == NO_COMPATIBILITY ]]; then
                if grep -Fq 'getLabel(' "$dump"; then exit 1; fi
                echo "$v $mode $state no bridge"
            else
                grep -Fq 'getLabel(int)' "$dump"
                expected='nested=[class [Ljava/lang/Byte;]'
                if [[ $state == ic ]]; then expected='nested=[class B]'; fi
                grep -Fq "$expected" "$dump" || { echo "Recheck $dump for an upstream change"; exit 1; }
                echo "$v $mode $state $expected"
            fi
        done
    done
done
