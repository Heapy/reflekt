#!/usr/bin/env bash
# A related class can change the answer without changing the ABI of the class in the query.
set -euo pipefail
cd "$(dirname "$0")/.."
export LC_ALL=C
version=${1:-2.5.0}
[[ "$version" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]] || exit 2
dir=build/visibility-$version
clean=build/visibility-clean-$version
src=src/main/kotlin
for project in "$dir" "$clean" "$dir-members" "$clean-members" "$dir-rows" "$clean-rows" \
    "$dir-tokens" "$clean-tokens" "$dir-marker-rows" "$clean-marker-rows" "$dir-writers" "$clean-writers"; do
    mkdir -p "$project/$src"
    cp integration/gradle.properties "$project/"
    sed '/^rootProject.name/,$d' integration/settings.gradle.kts > "$project/settings.gradle.kts"
    echo 'rootProject.name = "visibility"' >> "$project/settings.gradle.kts"
    cat > "$project/build.gradle.kts" <<'GRADLE'
plugins {
    kotlin("jvm")
    id("io.heapy.reflekt")
    application
}
application { mainClass = "query.MainKt" }
kotlin.compilerOptions.freeCompilerArgs.add("-Xverify-ir=error")
reflekt {
    val policy = providers.gradleProperty("policy").get()
    mode.set(io.heapy.reflekt.ReflectionMode.valueOf(policy))
    if (projectDir.name.endsWith("-writers")) {
        disabledOptimizations.set(io.heapy.reflekt.Optimization.values().toSet())
    } else if (projectDir.name.endsWith("-rows")) {
        indexIncludes.set(setOf("api.Methods", "api.Properties", "api.Complete", "api.Included", "api.Root",
            "api.Outer.Child", "query.Local"))
    } else if (policy == "HYBRID") indexIncludes.set(
        if (projectDir.name.endsWith("-members")) setOf("api.MethodChild", "api.ParameterChild", "api.PropertyChild",
            "api.GetterChild", "api.SetterChild", "api.SetParameterChild", "api.JvmChild")
        else setOf("api.State", "api.Loading")
    )
}
GRADLE
done

model() {
    local visibility=$1 retention=$2
    echo "package api; $visibility object Loading : State" > "$dir/$src/Loading.kt"
    echo "package api; class Catalog { $visibility class Entry }" > "$dir/$src/Catalog.kt"
    echo "package api; class Owner { $visibility companion object Named }" > "$dir/$src/Owner.kt"
    echo "package api; @Retention(AnnotationRetention.$retention) $visibility annotation class Tag" > "$dir/$src/Tag.kt"
}

query() {
    cat > "$dir/$src/$1.kt" <<KOTLIN
package query
import api.*
import kotlin.reflect.full.*
fun $1() = try { ($2).toString() } catch (_: UnsupportedOperationException) { "unavailable" }
KOTLIN
}

echo 'package api; sealed interface State' > "$dir/$src/State.kt"
echo 'package api; @Tag class Model' > "$dir/$src/Model.kt"
query sealedQuery 'State::class.sealedSubclasses.size'
query nestedQuery 'Catalog::class.nestedClasses.size'
query companionQuery 'Owner::class.companionObject?.simpleName'
query annotationsQuery 'Model::class.annotations.size'
cat > "$dir/$src/Main.kt" <<'KOTLIN'
package query
fun main() {
    println("state " + listOf(sealedQuery(), nestedQuery(), companionQuery(), annotationsQuery()))
}
KOTLIN

run() {
    local project=$1 tag=$2
    shift 2
    touch "$project/started"
    if ./gradlew -p "$project" -Pcompiler="$version" -Ppolicy="$policy" -Pkotlin.incremental=true \
        --no-build-cache --console=plain "$@" run > "$project/$tag.log" 2>&1; then
        grep '^state ' "$project/$tag.log" > "$project/$tag.txt"
        javap -p -c "$project"/build/classes/kotlin/main/api/ReflektIndex_*.class \
            "$project"/build/classes/kotlin/main/query/*QueryKt.class > "$project/$tag.bytecode"
    else
        local expected='^e: .*/([^/]+\.kt:[0-9]+:[0-9]+) Reflekt STRICT: ([^ ]+) \(indexed operation may require JVM fallback\)$'
        if grep '^e:' "$project/$tag.log" | grep -Ev "$expected"; then exit 1; fi
        sed -En "s#$expected#\\1 \\2#p" "$project/$tag.log" | sort > "$project/$tag.txt"
        test -s "$project/$tag.txt" || { tail -50 "$project/$tag.log"; exit 1; }
    fi
}

# Sealed parents appear in a Kotlin compile iteration without a dirty-member reason.
check_sources() {
    local tag=$1
    shift
    local reports=("$dir"/build/reports/kotlin-build/*.txt)
    local report=${reports[${#reports[@]}-1]}
    if [[ ! "$report" -nt "$dir/started" ]] || grep -Fq 'Non-incremental compilation' "$report"; then
        echo "Expected a fresh incremental report at $report" >&2
        exit 1
    fi
    sed -En 's|^    src/main/kotlin/([^ ]+)\.kt( <-.*)?$|\1|p' "$report" | sort -u > "$dir/$tag.sources"
    printf '%s\n' "$@" | sort -u | diff -u - "$dir/$tag.sources" || failed=1
}

failed=0
trial() {
    local tag=$1 expected=$2
    shift 2
    cp "$dir/$src"/*.kt "$clean/$src/"
    run "$dir" "$tag" "$@"
    if [[ $policy == REPORT ]]; then
        run "$clean" "$tag" clean --info
    else
        run "$clean" "$tag" clean
    fi
    printf '%s\n' "$expected" > "$dir/$tag.expected"
    echo "Comparing $version $tag"
    sed -E 's/^[^ ]+\.kt:[0-9]+:[0-9]+ //' "$clean/$tag.txt" | diff -u "$dir/$tag.expected" - || failed=1
    diff -u "$clean/$tag.txt" "$dir/$tag.txt" || failed=1
    if grep -q '^state ' "$clean/$tag.txt" && grep -q '^state ' "$dir/$tag.txt"; then
        diff -u "$clean/$tag.bytecode" "$dir/$tag.bytecode" > "$dir/$tag.diff" || {
            head -24 "$dir/$tag.diff"
            failed=1
        }
    fi
}

visible='state [1, 1, Named, 1]'
for policy in HYBRID STRICT; do
    model public RUNTIME
    trial "$policy-public" "$visible" clean
    model internal RUNTIME
    if [[ $policy == STRICT ]]; then
        trial "$policy-internal" $'annotations\nnestedClasses\nsealedSubclasses'
    else
        trial "$policy-internal" 'state [unavailable, unavailable, Named, unavailable]'
    fi
    affected=(Catalog Loading Owner State Tag Model annotationsQuery companionQuery nestedQuery)
    if [[ $policy == STRICT ]]; then affected+=(sealedQuery); fi
    check_sources "$policy-internal" "${affected[@]}"
    model public RUNTIME
    trial "$policy-restored" "$visible"
    # Kotlin performs a clean compilation after the expected STRICT compilation failure.
    if [[ $policy == HYBRID ]]; then check_sources "$policy-restored" "${affected[@]}"; fi
    # Isolate the companion from other failing queries so STRICT has to execute the internal case.
    echo 'package api; class Owner { internal companion object Named }' > "$dir/$src/Owner.kt"
    trial "$policy-internal-owner" "$visible"
    check_sources "$policy-internal-owner" Owner companionQuery
    echo 'package api; class Owner { private companion object Named }' > "$dir/$src/Owner.kt"
    if [[ $policy == STRICT ]]; then
        trial "$policy-private-owner" 'companionObject'
    else
        trial "$policy-private-owner" 'state [1, 1, unavailable, 1]'
    fi
    check_sources "$policy-private-owner" Owner companionQuery
    model public RUNTIME
    trial "$policy-public-owner" "$visible"
    if [[ $policy == HYBRID ]]; then check_sources "$policy-public-owner" Owner companionQuery; fi
    model public BINARY
    trial "$policy-binary" 'state [1, 1, Named, 0]'
    check_sources "$policy-binary" Tag Model annotationsQuery
    model public RUNTIME
    trial "$policy-runtime" "$visible"
    check_sources "$policy-runtime" Tag Model annotationsQuery
done
# Prove both the local specialization and a cross-file lookup through the index.
echo 'package api; open class Root; fun localCount() = Root::class.sealedSubclasses.size' > "$dir/$src/State.kt"
echo 'package api; object Loading : Root()' > "$dir/$src/Loading.kt"
query sealedQuery 'listOf(Root::class.sealedSubclasses.size, localCount())'
trial nonsealed 'state [[0, 0], 1, Named, 1]'
# Separate child files prove each dependency, even when only one kind of annotation is present.
policy=HYBRID
dir="$dir-members"
clean="$clean-members"
kinds=(Method Parameter Property Getter Setter SetParameter)
children=()
if [[ $version == 2.5.0 ]]; then children+=(JvmChild); fi
for kind in "${kinds[@]}"; do
    echo "package api; class ${kind}Child : ${kind}Base()" > "$dir/$src/${kind}Child.kt"
    children+=("${kind}Child")
done
cat > "$dir/$src/Base.kt" <<'KOTLIN'
package api
open class MethodBase { @Tag fun route() = 0 }
interface Routing { fun route(n: Int): Int }
open class ParameterBase { fun route(@Tag n: Int) = n }
open class PropertyBase { @Tag val count = 1 }
open class GetterBase { @get:Tag val count = 1 }
open class SetterBase { @set:Tag var count = 1 }
open class SetParameterBase { @setparam:Tag var count = 1 }
KOTLIN
echo 'package api; class JvmChild : Routing, ParameterBase()' > "$dir/$src/JvmChild.kt"
cat > "$dir/$src/MemberQuery.kt" <<'KOTLIN'
package query
import api.*
import kotlin.reflect.*
import kotlin.reflect.full.*

private fun KClass<*>.route() = memberFunctions.single { it.name == "route" }
private fun KClass<*>.count() = memberProperties.single { it.name == "count" }
private fun KClass<*>.writer() = (count() as KMutableProperty<*>).setter
private fun read(annotations: () -> List<Annotation>) = try {
    annotations().joinToString { it.annotationClass.simpleName!! }.ifEmpty { "none" }
} catch (_: kotlin.jvm.KotlinReflectionNotSupportedError) { "requiresFull" }

fun memberQuery() = listOf(
    read { MethodChild::class.route().annotations },
    read { ParameterChild::class.route().parameters.last().annotations },
    read { PropertyChild::class.count().annotations },
    read { GetterChild::class.count().getter.annotations },
    read { SetterChild::class.writer().annotations },
    read { SetParameterChild::class.writer().parameters.last().annotations },
    read { JvmChild::class.route().parameters.last().annotations }
)
KOTLIN
echo 'package query; fun main() = println("state " + memberQuery())' > "$dir/$src/Main.kt"
for phase in binary runtime restored visible internal public; do
    visibility=public
    retention=RUNTIME
    value=Tag
    case $phase in
        binary|restored) retention=BINARY; value=none ;;
        internal) visibility=internal; value=requiresFull ;;
    esac
    echo "package api; @Retention(AnnotationRetention.$retention) $visibility annotation class Tag" > "$dir/$src/Tag.kt"
    physical=none
    if [[ $version == 2.5.0 ]]; then physical=$value; fi
    expected="state [$value, $value, $value, $value, $value, $value, $physical]"
    if [[ $phase == binary ]]; then
        trial "$phase" "$expected" clean
    else
        trial "$phase" "$expected"
        check_sources "$phase" Tag Base "${children[@]}"
    fi
done

# An inaccessible annotation keeps a fake override in the parent provider. Exercise both
# category masks, declared-only queries and a complete parent with an unindexed marker.
dir="${dir%-members}-rows"
clean="${clean%-members}-rows"
cat > "$dir/$src/Parent.kt" <<'KOTLIN'
package api
private annotation class Hook
open class Actions { @Hook fun route(@Hook n: Int) = n }
open class Fields { @get:Hook val id = 1 }
open class Included { @Hook val count = 1; @Hook fun run() = 0 }
KOTLIN
cat > "$dir/$src/Child.kt" <<'KOTLIN'
package api
interface Marker
class Methods : Actions()
class Properties : Fields()
class Complete : Included(), Marker
class Outer { inner class Child : Included() }
KOTLIN
echo 'package query; fun main() = println("state " + rows())' > "$dir/$src/Main.kt"
rows() {
    cat > "$dir/$src/RowsQuery.kt" <<'KOTLIN'
package query
import api.*
import kotlin.reflect.full.*
private fun read(block: () -> Int) = try { block().toString() } catch (_: UnsupportedOperationException) { "unavailable" }
fun rows() = listOf(
    read { Methods::class.declaredMemberFunctions.size },
    read { Properties::class.declaredMemberProperties.size },
    read { Methods::class.memberProperties.size },
    read { Properties::class.memberFunctions.size },
    read { Complete::class.memberFunctions.size },
    read { Complete::class.memberProperties.size },
    read { Outer.Child::class.memberFunctions.size },
    read { Outer.Child::class.memberProperties.size },
KOTLIN
    if [[ $1 == missing ]]; then
        cat >> "$dir/$src/RowsQuery.kt" <<'KOTLIN'
    read { Methods::class.memberFunctions.size },
    read { Properties::class.memberProperties.size },
KOTLIN
    fi
    echo ')' >> "$dir/$src/RowsQuery.kt"
}
check_rows() {
    local project
    for project in "$dir" "$clean"; do
        PYTHONPATH=integration python3 - "$project" "$policy" "$@" <<'PY'
from collections import Counter
from pathlib import Path
import sys
from mode_diagnostics import diagnostics, require_same
project, mode, accepted, blocked = Path(sys.argv[1]), *sys.argv[2:5]
if f" Reflekt {mode}: " in (project / f"{mode}-{accepted}.log").read_text():
    raise ValueError(f"{mode} rejected a complete or declared-only query")
reason = "indexed operation may require JVM fallback"
expected = Counter()
for site in sys.argv[5:]:
    name, line, method, field = site.split(":")
    source = project / "src/main/kotlin" / name
    expected[source, int(line), int(method), "memberFunctions", reason] += 1
    expected[source, int(line) + 1, int(field), "memberProperties", reason] += 1
events = diagnostics((project / f"{mode}-{blocked}.log").read_text(), mode)
actual = Counter((Path(file.removeprefix("file://")).resolve().relative_to(Path.cwd()), *site) for file, *site in events)
require_same(mode, expected, actual)
PY
    done
}
for policy in REPORT STRICT; do
    rows complete
    trial "$policy-available" 'state [0, 0, 0, 3, 4, 1, 4, 1]' clean --info
    rows missing
    if [[ $policy == STRICT ]]; then
        trial "$policy-missing" $'memberFunctions\nmemberProperties' --info
    else
        trial "$policy-missing" 'state [0, 0, 0, 3, 4, 1, 4, 1, unavailable, unavailable]' --info
        check_sources "$policy-missing" RowsQuery
    fi
    check_rows available missing RowsQuery.kt:14:27:30
done

# A self-contained parent can publish a complete inheritable group even when its
# own member list omits private declarations.
echo 'package api; class Complete : Included()' > "$dir/$src/Child.kt"
cat > "$dir/$src/RowsQuery.kt" <<'KOTLIN'
package query
import api.Included
import kotlin.reflect.full.*
class Local : Included()
fun read(block: () -> Int) = try { block().toString() } catch (_: UnsupportedOperationException) { "unavailable" }
fun local() = listOf(
    read { Local::class.memberFunctions.size },
    read { Local::class.memberProperties.size },
)
KOTLIN
cat > "$dir/$src/Main.kt" <<'KOTLIN'
package query
import api.Complete
import kotlin.reflect.full.*
fun main() {
    val remote = listOf(
        read { Complete::class.memberFunctions.size },
        read { Complete::class.memberProperties.size },
    )
    println("state " + local() + " " + remote)
}
KOTLIN
included() {
    cat > "$dir/$src/Parent.kt" <<KOTLIN
package api
private annotation class Hook
open class Included${2:-} {
    @Hook fun route() = 0
    @get:Hook val id = 1
    $1
}
KOTLIN
}
method='inline fun <reified T> probe(x: Any) = x is T'
field='val String.x get() = 1'
unavailable='state [unavailable, unavailable] [unavailable, unavailable]'
for policy in HYBRID REPORT STRICT; do
    included ''
    trial "$policy-complete" 'state [4, 1] [4, 1]' clean --info
    if [[ $policy == HYBRID ]]; then
        included "private $method"
        trial "$policy-private-method" 'state [4, 1] [4, 1]'
    fi
    included "private $method; private $field"
    trial "$policy-private" 'state [4, 1] [4, 1]' --info
    check_sources "$policy-private" Parent Child Main RowsQuery
    if [[ $policy == HYBRID ]]; then
        echo '// Only the class-file facts of the parent remain.' >> "$dir/$src/RowsQuery.kt"
        trial "$policy-private-query" 'state [4, 1] [4, 1]'
        check_sources "$policy-private-query" RowsQuery
        included "private $field"
        trial "$policy-private-field" 'state [4, 1] [4, 1]'
        included "$method"
        trial "$policy-method" 'state [unavailable, 1] [unavailable, 1]'
    fi
    included "$method; protected $field"
    if [[ $policy == STRICT ]]; then
        trial "$policy-blocked" $'memberFunctions\nmemberProperties\nmemberFunctions\nmemberProperties' --info
    else
        trial "$policy-blocked" "$unavailable" --info
    fi
    if [[ $policy == HYBRID ]]; then
        # Main reads the live table. Its existing bytecode must observe the newly missing property.
        check_sources "$policy-blocked" Parent Child RowsQuery
        echo '// Resolve the inherited omissions using the class file.' >> "$dir/$src/RowsQuery.kt"
        trial "$policy-query" "$unavailable"
        check_sources "$policy-query" RowsQuery
        included "protected $field"
        trial "$policy-field" 'state [4, unavailable] [4, unavailable]'
        continue
    fi
    check_sources "$policy-blocked" Parent Child Main RowsQuery
    check_rows complete blocked Main.kt:6:32:32 RowsQuery.kt:7:25:25
    check_rows private blocked Main.kt:6:32:32 RowsQuery.kt:7:25:25
done

# A parent which must itself fetch inherited rows needs a complete declared group
# before it can merge them. Exercise that branch and the owner's own queries.
policy=REPORT
cat > "$dir/$src/Root.kt" <<'KOTLIN'
package api
private annotation class Hidden
open class Root {
    @Hidden fun original() = 0
    @get:Hidden val number = 1
}
KOTLIN
included '' ' : Root()'
trial REPORT-chain 'state [5, 2] [5, 2]' clean --info
included "private $method; private $field" ' : Root()'
trial REPORT-chain-omission "$unavailable" --info
check_rows chain chain-omission Main.kt:6:32:32 RowsQuery.kt:7:25:25
included "private $method; private $field"
sed 's/Complete/Included/g' "$dir/$src/Main.kt" > "$dir/owner.kt"
mv "$dir/owner.kt" "$dir/$src/Main.kt"
trial REPORT-owner 'state [4, 1] [unavailable, unavailable]' --info
check_sources REPORT-owner Child Main Parent RowsQuery
# Changing both Parent and Main compiles Main twice. Each invocation must report
# exactly the two owner queries. The clean build sees all four queries at once.
PYTHONPATH=integration python3 - "$dir" "$clean" <<'PY'
from pathlib import Path
import re
import sys
from mode_diagnostics import diagnostics

incremental, clean = map(Path, sys.argv[1:])
report = max((incremental / "build/reports/kotlin-build").glob("*.txt")).read_text()
if len(re.findall(r"^    src/main/kotlin/Main.kt(?: <-.*)?$", report, re.M)) != 2:
    raise ValueError("Expected two incremental compilations of Main.kt")
for project, calls in ((incremental, [2, 4]), (clean, [4])):
    log = (project / "REPORT-owner.log").read_text()
    prefix, *parts = log.split("i: Reflekt compilation report: calls=")
    if "Reflekt REPORT:" in prefix or [int(p.split()[0]) for p in parts] != calls:
        raise ValueError("Missing or repeated compiler report")
    owner = (project / "src/main/kotlin/Main.kt").resolve()
    for part in parts:
        actual = [(Path(name.removeprefix("file://")).resolve(), *event) for name, *event in diagnostics(part, "REPORT")]
        reason = "indexed operation may require JVM fallback"
        expected = [(owner, 6, 32, "memberFunctions", reason), (owner, 7, 32, "memberProperties", reason)]
        if sorted(actual) != expected:
            raise ValueError(f"Unexpected owner diagnostics: {actual}")
PY

compare_providers() {
    local tag=$1 package=$2 project
    for project in "$dir" "$clean"; do
        (cd "$project/build/classes/kotlin/main" && shasum -a 256 "$package"/ReflektIndex_*.class | LC_ALL=C sort) \
            > "$project/$tag.sha"
    done
    diff -u "$clean/$tag.sha" "$dir/$tag.sha" || failed=1
}

# A copied fake override can name types absent from its own file. Move each kind of
# row independently between the child and parent by changing only token visibility.
dir="${dir%-rows}-tokens"
clean="${clean%-rows}-tokens"
policy=REPORT
echo 'package api; annotation class Tag(val type: kotlin.reflect.KClass<*>)' > "$dir/$src/Tag.kt"
children=()
if [[ $version == 2.5.0 ]]; then children+=(JvmChild); fi
for kind in Method Parameter Property Getter Setter SetParameter Array Nested Owner; do
    echo "package child; class ${kind}Child : api.${kind}Base()" > "$dir/$src/${kind}Child.kt"
    children+=("${kind}Child")
done
echo 'package child; class JvmChild : api.Protocol, api.ParameterBase()' > "$dir/$src/JvmChild.kt"
if [[ $version == 2.5.0 ]]; then children+=(JvmChild); fi
for kind in Return Argument Generic Bound; do
    echo "package child; class ${kind}Child : api.Slots.${kind}Base()" > "$dir/$src/${kind}Child.kt"
    children+=("${kind}Child")
done
for project in "$dir" "$clean"; do
    mkdir -p "$project/src/main/java/api"
    cat > "$project/src/main/java/api/Slots.java" <<'JAVA'
package api;
public class Slots {
    public static class ReturnBase { public Slot value() { return null; } }
    public static class ArgumentBase { public int value(Slot arg) { return 1; } }
    public static class GenericBase { public java.util.List<Slot> value() { return null; } }
    public static class BoundBase { public <T extends Slot> int value() { return 1; } }
}
JAVA
done
cat > "$dir/$src/TokenQuery.kt" <<'KOTLIN'
package query
import child.*
import kotlin.reflect.full.*
private fun read(block: () -> Int) = try { block().toString() } catch (_: UnsupportedOperationException) { "unavailable" }
fun tokens() = listOf(
    MethodChild::class.memberFunctions.size, ParameterChild::class.memberFunctions.size,
    PropertyChild::class.memberProperties.size, GetterChild::class.memberProperties.size,
    SetterChild::class.memberProperties.size, SetParameterChild::class.memberProperties.size,
    ArrayChild::class.memberFunctions.size, NestedChild::class.memberFunctions.size, OwnerChild::class.memberFunctions.size,
    read { ReturnChild::class.memberFunctions.size }, read { ArgumentChild::class.memberFunctions.size },
    read { GenericChild::class.memberFunctions.size }, read { BoundChild::class.memberFunctions.size },
    JvmChild::class.memberFunctions.single { it.name == "route" }.parameters.last().annotations.size,
)
KOTLIN
echo 'package query; fun main() = println("state " + tokens())' > "$dir/$src/Main.kt"
for phase in public private restored; do
    visibility=public
    java_visibility=public
    value=4
    if [[ $phase == private ]]; then visibility=private; java_visibility=; value=unavailable; fi
    cat > "$dir/$src/Base.kt" <<KOTLIN
package api
$visibility class Token
$visibility class Vault { class Entry; annotation class Marker }
open class MethodBase { @Tag(Token::class) fun route() = 0 }
interface Protocol { fun route(n: Int): Int }
open class ParameterBase { fun route(@Tag(Token::class) n: Int) = n }
open class PropertyBase { @Tag(Token::class) val count = 1 }
open class GetterBase { @get:Tag(Token::class) val count = 1 }
open class SetterBase { @set:Tag(Token::class) var count = 1 }
open class SetParameterBase { @setparam:Tag(Token::class) var count = 1 }
open class ArrayBase { @Tag(Array<Token>::class) fun route() = 0 }
open class NestedBase { @Tag(Vault.Entry::class) fun route() = 0 }
open class OwnerBase { @Vault.Marker fun route() = 0 }
KOTLIN
    for project in "$dir" "$clean"; do
        echo "package api; $java_visibility class Slot {}" > "$project/src/main/java/api/Slot.java"
    done
    markers=0
    if [[ $version == 2.5.0 ]]; then markers=1; fi
    expected="state [4, 4, 1, 1, 1, 1, 4, 4, 4, $value, $value, $value, $value, $markers]"
    if [[ $phase == public ]]; then
        trial "$phase" "$expected" clean
    else
        trial "$phase" "$expected"
        check_sources "$phase" Base "${children[@]}" TokenQuery
    fi
    compare_providers "$phase" child
done

# An unindexed interface with only private declarations supplies no inherited rows.
# Re-read its ABI once from the query, then independently from the child provider.
dir="${dir%-tokens}-marker-rows"
clean="${clean%-tokens}-marker-rows"
echo 'package api; private annotation class Hook; open class Included { @Hook val count=1; @Hook fun run()=0 }' \
    > "$dir/$src/Parent.kt"
echo 'package api; class Complete : Included(), Marker' > "$dir/$src/Child.kt"
echo 'package query; fun main() = println("state " + rows())' > "$dir/$src/Main.kt"
for policy in REPORT STRICT; do
    echo 'package api; interface Marker { private fun helper() = 0; private val id get() = 0 }' > "$dir/$src/Marker.kt"
    cat > "$dir/$src/RowsQuery.kt" <<'KOTLIN'
package query
import api.*
import kotlin.reflect.full.*
private fun read(block: () -> Int) = try { block().toString() } catch (_: UnsupportedOperationException) { "unavailable" }
fun rows() = listOf(read { Complete::class.memberFunctions.size }, read { Complete::class.memberProperties.size })
KOTLIN
    trial "$policy-marker" 'state [4, 1]' clean --info
    compare_providers "$policy-marker" api
    for target in RowsQuery Child; do
        echo '// Read previously compiled marker.' >> "$dir/$src/$target.kt"
        trial "$policy-$target" 'state [4, 1]' --info
        check_sources "$policy-$target" "$target"
        compare_providers "$policy-$target" api
    done
    if grep -F " Reflekt $policy: " "$dir"/"$policy"-{marker,RowsQuery,Child}.log \
            "$clean"/"$policy"-{marker,RowsQuery,Child}.log; then
        echo "$policy rejected a complete class with a private-only interface" >&2
        exit 1
    fi
    # Public declarations make the interface a required provider again.
    echo 'package api; interface Marker { fun helper() = 0; val id get() = 0 }' > "$dir/$src/Marker.kt"
    if [[ $policy == STRICT ]]; then
        trial "$policy-public" $'memberFunctions\nmemberProperties' --info
    else
        trial "$policy-public" 'state [unavailable, unavailable]' --info
        compare_providers "$policy-public" api
        check_sources "$policy-public" Marker Child RowsQuery
        for project in "$dir" "$clean"; do
            grep -Fq 'Reflekt REPORT: memberFunctions (indexed operation may require JVM fallback)' "$project/$policy-public.log"
            grep -Fq 'Reflekt REPORT: memberProperties (indexed operation may require JVM fallback)' "$project/$policy-public.log"
        done
    fi
done

# Keep the query and child unchanged while a private field gains a writer method,
# becomes protected and returns to a field. No optional pass can supply the answer.
dir="${dir%-marker-rows}-writers"
clean="${clean%-marker-rows}-writers"
policy=REPORT
echo 'package api; class WriterChild : WriterBase()' > "$dir/$src/WriterChild.kt"
echo 'package query; fun main() = println("state " + writerQuery())' > "$dir/$src/Main.kt"
cat > "$dir/$src/WriterQuery.kt" <<'KOTLIN'
package query
import api.*
import kotlin.reflect.*

fun writerQuery() = listOf(WriterBase::class, WriterChild::class).map { type ->
    val property = type.members.single { it.name == "count" } as KMutableProperty<*>
    val writer = property.setter
    val input = writer.parameters.last()
    listOf(property.visibility, writer.visibility, writer.annotations.size, input.name, input.annotations.size)
}
KOTLIN
for phase in field method protected restored; do
    setter='private set'
    owner=PRIVATE
    child=PRIVATE
    slot='0, value, 0'
    if [[ $version == 2.4.21 ]]; then child=null; fi
    case $phase in
        method) setter='private set(@Tag input) { field = input }'; slot='1, input, 1' ;;
        protected) setter='protected set'; owner=PROTECTED; child=PROTECTED; slot='1, value, 0' ;;
    esac
    cat > "$dir/$src/WriterBase.kt" <<KOTLIN
package api
annotation class Tag
open class WriterBase {
    @set:Tag var count = 0
        $setter
}
KOTLIN
    expected="state [[PUBLIC, $owner, $slot], [PUBLIC, $child, $slot]]"
    if [[ $phase == field ]]; then
        trial "$phase" "$expected" clean --info
        sed -n 's|^.*WriterQuery.kt:\(.*Reflekt REPORT:.*\)|\1|p' "$dir/$phase.log" > "$dir/writer.report"
        test "$(wc -l < "$dir/writer.report")" -eq 6
    else
        trial "$phase" "$expected" --info
        check_sources "$phase" WriterBase WriterChild
        if grep -F 'Reflekt REPORT:' "$dir/$phase.log"; then failed=1; fi
    fi
    sed -n 's|^.*WriterQuery.kt:\(.*Reflekt REPORT:.*\)|\1|p' "$clean/$phase.log" \
        | diff -u "$dir/writer.report" - || failed=1
    compare_providers "$phase" api
done
diff -u "$dir/field.sha" "$dir/restored.sha" || failed=1
exit "$failed"
