#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
source integration/consumer-evidence.sh
version=${1:-2.5.0}
[[ "$version" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]] || exit 2
folder=build/consumer-$version
python3 integration/sync_consumer.py "$folder"
python3 integration/generate.py "$folder" "$version"
for module in oracle probe; do
    ./gradlew -p "$folder" -Pcompiler="$version" --console=plain ":$module:run" ":$module:installDist" > "$folder/$module.log" 2>&1 ||
        { cat "$folder/$module.log"; exit 1; }
    grep '^case ' "$folder/$module.log" > "$folder/$module.txt"
    check_known_differences "$module" "$folder/$module.log"
done
test "$(grep -c '^case conversion ' "$folder/oracle.txt")" -eq 37
test "$(grep -c '^case foreign-keys ' "$folder/oracle.txt")" -eq 14
grep -Fxq 'case foreign-keys annotated fresh fresh' "$folder/oracle.txt"
grep -Fxq 'case foreign-keys repeatable tag/null tag/null' "$folder/oracle.txt"
grep -Fxq 'case foreign-keys bound-repeatable tag/explicit tag/explicit' "$folder/oracle.txt"
grep -Fxq 'case foreign-keys annotated-setter kotlin.Unit kotlin.Unit' "$folder/oracle.txt"
grep -Fxq 'case foreign-keys omitted one:default one:default' "$folder/oracle.txt"
grep -Fxq 'case foreign-keys null one:null one:null' "$folder/oracle.txt"
grep -Fxq 'case foreign-keys suspend one:now one:default' "$folder/oracle.txt"
grep -Fxq 'case foreign-keys rejected changed two' "$folder/oracle.txt"
test "$(grep -c '^case class-annotations ' "$folder/oracle.txt")" -eq 10
test "$(grep -c '^case signature-annotations ' "$folder/oracle.txt")" -eq 3
test "$(grep -c '^case overload-annotations ' "$folder/oracle.txt")" -eq 3
test "$(grep -c '^case inherited-overloads ' "$folder/oracle.txt")" -eq 4
grep -Fxq 'case inherited-overloads property [nested, last]' "$folder/oracle.txt"
test "$(grep -c '^case bound-annotations ' "$folder/oracle.txt")" -eq 4
grep -Fxq 'case bound-annotations keys []' "$folder/oracle.txt"
test "$(grep -c '^case variable-annotations ' "$folder/oracle.txt")" -eq 4
grep -Fxq 'case variable-annotations cold []' "$folder/oracle.txt"
grep -Fxq 'case annotation-defaults nested [omitted, explicit]' "$folder/oracle.txt"
grep -Fxq 'case annotation-defaults several 4 supplied' "$folder/oracle.txt"
grep -Fxq 'case field-order bound [method, constructor, first, last]' "$folder/oracle.txt"
grep -Fxq 'case annotation-defaults failing [failure]' "$folder/oracle.txt"
test "$(grep -c '^case generic-caller ' "$folder/oracle.txt")" -eq 5
grep -Fxq 'case generic-caller token []' "$folder/oracle.txt"
grep -Fxq 'case generic-caller classifier [property]' "$folder/oracle.txt"
grep -Fxq 'case generic-caller setter [property, setter]' "$folder/oracle.txt"
test "$(grep -c '^case caller-annotations ' "$folder/oracle.txt")" -eq 9
grep -Fxq 'case caller-annotations missing [tag, input, output, other]' "$folder/oracle.txt"
grep -Fxq 'case caller-annotations setter [slot]' "$folder/oracle.txt"
grep -Fxq 'case class-annotations modifiers [owner, parent]' "$folder/oracle.txt"
grep -Fxq 'case class-annotations inherited [owner, parent, interface]' "$folder/oracle.txt"
grep -Fxq 'case class-annotations construction [creation, constructor]' "$folder/oracle.txt"
grep -Fxq 'case class-annotations subclass [relation]' "$folder/oracle.txt"
grep -Fxq 'case class-annotations setter [setter]' "$folder/oracle.txt"
grep -Fxq 'case class-annotations write [setter, contract]' "$folder/oracle.txt"
grep -Fxq 'case class-annotations companion [before, companion]' "$folder/oracle.txt"
test "$(grep -c '^case member-annotations ' "$folder/oracle.txt")" -eq 18
grep -Fxq 'case member-annotations bound-input [peer-input]' "$folder/oracle.txt"
grep -Fxq 'case member-annotations required [contains, get, required]' "$folder/oracle.txt"
grep -Fxq 'case member-annotations optional [optional, contains, get]' "$folder/oracle.txt"
grep -Fxq 'case member-annotations inline-default [contains, get, contains, inline]' "$folder/oracle.txt"
grep -Fxq 'case member-annotations mixed-default [mixed, contains, get, contains, contains]' "$folder/oracle.txt"
grep -Fxq 'case member-annotations bare-constructor [first, second]' "$folder/oracle.txt"
grep -Fxq 'case member-annotations explicit []' "$folder/oracle.txt"
grep -Fxq 'case member-annotations constructor [constructor]' "$folder/oracle.txt"
grep -Fxq 'case member-annotations input [constructor, method, input]' "$folder/oracle.txt"
if [[ $version == 2.4.21 ]]; then
    grep -Fxq 'case class-annotations declared [owner, parent, interface]' "$folder/oracle.txt"
    grep -Fxq 'case class-annotations getter []' "$folder/oracle.txt"
    grep -Fxq 'case class-annotations nested [before, companion, after]' "$folder/oracle.txt"
    grep -Fxq 'case overload-annotations declared [final, open, base, child]' "$folder/oracle.txt"
    grep -Fxq 'case overload-annotations property [final, open, base, child]' "$folder/oracle.txt"
    grep -Fxq 'case overload-annotations inherited [final, open, base, child]' "$folder/oracle.txt"
    grep -Fxq 'case inherited-overloads declared [argument, local, fixed]' "$folder/oracle.txt"
    grep -Fxq 'case inherited-overloads merged [argument, local, fixed]' "$folder/oracle.txt"
    grep -Fxq 'case inherited-overloads bounds [first, second]' "$folder/oracle.txt"
    grep -Fxq 'case bound-annotations result [class, interface]' "$folder/oracle.txt"
    grep -Fxq 'case bound-annotations input [argument]' "$folder/oracle.txt"
    grep -Fxq 'case bound-annotations variables [variable]' "$folder/oracle.txt"
    grep -Fxq 'case variable-annotations receiver [receiver]' "$folder/oracle.txt"
    grep -Fxq 'case variable-annotations token [receiver, token]' "$folder/oracle.txt"
    grep -Fxq 'case variable-annotations repeated [receiver, token, repeated]' "$folder/oracle.txt"
    grep -Fxq 'case generic-caller named [key0, key1, method, target]' "$folder/oracle.txt"
    grep -Fxq 'case generic-caller missing [owner, missing]' "$folder/oracle.txt"
    grep -Fxq 'case signature-annotations members [tags, accept, route] [tag, input, output, other]' "$folder/oracle.txt"
    grep -Fxq 'case signature-annotations getter [tag, input, output, other]' "$folder/oracle.txt"
    grep -Fxq 'case signature-annotations bound [tag, input, output, other]' "$folder/oracle.txt"
    grep -Fxq 'case caller-annotations receiver [tag, input, output, other]' "$folder/oracle.txt"
    grep -Fxq 'case caller-annotations value [tag, input, output, other]' "$folder/oracle.txt"
    grep -Fxq 'case caller-annotations constructor [payload, key]' "$folder/oracle.txt"
    grep -Fxq 'case caller-annotations parameter [payload, key, contains]' "$folder/oracle.txt"
    grep -Fxq 'case caller-annotations implicit [slot]' "$folder/oracle.txt"
    grep -Fxq 'case caller-annotations rejected [first, code, last, result, contains]' "$folder/oracle.txt"
    grep -Fxq 'case caller-annotations omitted [first, code, last, result, contains, method]' "$folder/oracle.txt"
    grep -Fxq 'case member-annotations package []' "$folder/oracle.txt"
    grep -Fxq 'case companion-scan [bridge, parameter] [bridge, parameter, field]' "$folder/oracle.txt"
    grep -Fxq 'case field-order method [method, constructor, first, last]' "$folder/oracle.txt"
    grep -Fxq 'case member-annotations bound-getter [peer, ctor] [peer, ctor]' "$folder/oracle.txt"
    grep -Fxq 'case member-annotations static-getter [reader] [reader]' "$folder/oracle.txt"
    grep -Fxq 'case member-annotations static-setter [writer] [writer]' "$folder/oracle.txt"
    grep -Fxq 'case member-annotations static-argument []' "$folder/oracle.txt"
    grep -Fxq 'case member-annotations bare-method []' "$folder/oracle.txt"
    grep -Fxq 'case member-annotations default default [constructor, method, input]' "$folder/oracle.txt"
    grep -Fxq 'case member-annotations getter true/true' "$folder/oracle.txt"
    grep -Fxq 'case member-annotations retry ExceptionInInitializerError [broken]' "$folder/oracle.txt"
else
    grep -Fxq 'case class-annotations declared [owner, parent]' "$folder/oracle.txt"
    grep -Fxq 'case class-annotations getter [getter]' "$folder/oracle.txt"
    grep -Fxq 'case class-annotations nested [before, companion]' "$folder/oracle.txt"
    grep -Fxq 'case overload-annotations declared []' "$folder/oracle.txt"
    grep -Fxq 'case overload-annotations property [final]' "$folder/oracle.txt"
    grep -Fxq 'case overload-annotations inherited [final, base, child]' "$folder/oracle.txt"
    grep -Fxq 'case inherited-overloads declared []' "$folder/oracle.txt"
    grep -Fxq 'case inherited-overloads merged [local, fixed, argument]' "$folder/oracle.txt"
    grep -Fxq 'case inherited-overloads bounds [first]' "$folder/oracle.txt"
    test "$(grep -c '^case bound-annotations [a-z]* \[\]$' "$folder/oracle.txt")" -eq 4
    test "$(grep -c '^case variable-annotations [a-z]* \[\]$' "$folder/oracle.txt")" -eq 4
    grep -Fxq 'case generic-caller named [key0, key1]' "$folder/oracle.txt"
    grep -Fxq 'case generic-caller missing []' "$folder/oracle.txt"
    grep -Fxq 'case signature-annotations members [route, accept, tags] []' "$folder/oracle.txt"
    grep -Fxq 'case signature-annotations getter []' "$folder/oracle.txt"
    grep -Fxq 'case signature-annotations bound [tag]' "$folder/oracle.txt"
    grep -Fxq 'case caller-annotations receiver [tag]' "$folder/oracle.txt"
    grep -Fxq 'case caller-annotations value [tag, input, output]' "$folder/oracle.txt"
    grep -Fxq 'case caller-annotations constructor []' "$folder/oracle.txt"
    grep -Fxq 'case caller-annotations parameter [contains, payload, key]' "$folder/oracle.txt"
    grep -Fxq 'case caller-annotations implicit []' "$folder/oracle.txt"
    grep -Fxq 'case caller-annotations rejected [code, contains]' "$folder/oracle.txt"
    grep -Fxq 'case caller-annotations omitted [code, contains, first, result, last, method]' "$folder/oracle.txt"
    grep -Fxq 'case member-annotations package [package]' "$folder/oracle.txt"
    grep -Fxq 'case member-annotations bound-getter [] [peer, ctor]' "$folder/oracle.txt"
    grep -Fxq 'case companion-scan [] [bridge, parameter, field]' "$folder/oracle.txt"
    grep -Fxq 'case field-order method []' "$folder/oracle.txt"
    grep -Fxq 'case member-annotations static-getter [] [reader]' "$folder/oracle.txt"
    grep -Fxq 'case member-annotations static-setter [] [writer]' "$folder/oracle.txt"
    grep -Fxq 'case member-annotations static-argument [method, input]' "$folder/oracle.txt"
    grep -Fxq 'case member-annotations bare-method [first, second]' "$folder/oracle.txt"
    grep -Fxq 'case member-annotations default default [constructor, method]' "$folder/oracle.txt"
    grep -Fxq 'case member-annotations getter true/false' "$folder/oracle.txt"
    grep -Fxq 'case member-annotations retry NoClassDefFoundError [broken]' "$folder/oracle.txt"
fi
check_value_unboxing() {
    local cases=$1
    test "$(grep -c '^case projected-value ' "$cases")" -eq 72
    grep -Fxq 'case projected-value CodeStore 1 by Id(value=0) 1' "$cases"
    grep -Fxq 'case projected-value CodeStore 2 typed IllegalArgumentException(null) 0' "$cases"
    grep -Fxq 'case projected-default Id(value=8) Id(value=8) 10' "$cases"
    grep -Fxq 'case projected-default null Id(value=0) 10' "$cases"
    grep -Fxq 'case projected-default 2 IllegalArgumentException(null) 0' "$cases"
    test "$(grep -c '^case projected-writer ' "$cases")" -eq 4
    grep -Fxq 'case projected-writer 0 ok 1' "$cases"
    grep -Fxq 'case projected-writer 1 ok 1' "$cases"
    grep -Fxq 'case projected-writer 2 rejected(null) 0' "$cases"
    grep -Fxq 'case projected-writer 3 rejected(null) 0' "$cases"
    test "$(grep -c '^case value-unbox ' "$cases")" -eq 19
    test "$(grep -c '^case value-unbox .* IllegalArgumentException(null) \[\]$' "$cases")" -eq 13
    test "$(grep -c '^case value-unbox option-.* NullPointerException(null) \[\]$' "$cases")" -eq 3
    grep -Fxq 'case value-unbox file-good 10 [file, default, method]' "$cases"
    grep -Fxq 'case value-unbox constructor-good 10 [class, default, body]' "$cases"
    grep -Fxq 'case value-unbox constructor-zero 3 [body]' "$cases"
    grep -Fxq 'case value-argument ctor 1 IllegalArgumentException(null) calls=0 inits=0' "$cases"
}
check_value_unboxing "$folder/oracle.txt"
if [[ -n ${REFLEKT_CONVERSION_JAVA:-} ]]; then
    run_scenarios "$folder" oracle "$folder/oracle/build/install/oracle/lib/*"
    cases="$folder/jvm-oracle.txt"
    # Full no longer exposes Enum.finalize on JDK 25.
    test "$(grep -vc '^case enumProtected finalize ' "$folder/oracle.txt")" -eq "$(wc -l < "$cases")"
    test "$(grep -c '^case enumProtected ' "$cases")" -eq 1
    grep -Fxq 'case enumProtected clone PROTECTED [InaccessibleObjectException, false]' "$cases"
    test "$(grep -c '^case conversion ' "$cases")" -eq 37
    grep -Fxq 'case conversion create-2-7-typed ClassCastException' "$cases"
    grep -Fxq 'case conversion before-default NullPointerException' "$cases"
    grep -Fxq 'case conversion last-null NullPointerException' "$cases"
    grep -Fxq 'case conversion last-wrong ClassCastException' "$cases"
    check_value_unboxing "$cases"
    compare_scenarios "$folder" "$version" probe
fi
grep -Fxq 'case private-literals [[IllegalAccessException, IllegalAccessException, created], [public nested]]' "$folder/oracle.txt"
grep -Fxq 'case custom-class [false, true, 8, [8, 3], read, member, created, custom visibility] [members, members, constructors]' "$folder/oracle.txt"
# ParentView delegates equals to MirrorOwner::class. Even the self-query traverses its parents.
grep -Fxq 'case custom-parents [true, true, 0, true, [String], false, true, false, false] [parameters, parents, parents, parents, parents]' "$folder/oracle.txt"
grep -Fxq 'case custom-extensions [[read, read], default, true, true] [members, constructors, nested, nested]' "$folder/oracle.txt"
grep -Fxq 'case custom-hierarchy [[FactoryOwner, FactoryStep, FactoryRoot, Any], true] [parents, parents]' "$folder/oracle.txt"
grep -Fxq 'case custom-arity [IllegalArgumentException, IllegalArgumentException, IllegalArgumentException] [parameters]' "$folder/oracle.txt"
grep -Fxq 'case recreated-receiver [true, false]' "$folder/oracle.txt"
grep -Fxq 'private dynamic [[IllegalAccessException, IllegalAccessException], []]' "$folder/oracle.log"
grep -Fxq 'case java-literals [[IllegalAccessException, created], [public nested]]' "$folder/oracle.txt"
grep -Fxq 'java unindexed [[IllegalAccessException, created, IllegalAccessException], [public nested]]' "$folder/oracle.log"
for kind in members declared; do
    test "$(grep -c "^case order-$kind " "$folder/oracle.txt")" -eq 1
done
test "$(grep -c '^case generic-constructors ' "$folder/oracle.txt")" -eq 2
test "$(grep -c '^case mappedToken ' "$folder/oracle.txt")" -eq 10
test "$(grep -c '^case value-argument ' "$folder/oracle.txt")" -eq 161
grep -Fxq 'case hidden-parent [[Parent], [own], 1, Hook, cases.parent.Token, cases.parent.Token, 3, Hook, cases.parent.Token, 4]' "$folder/oracle.txt"
indexes=("$folder"/probe/build/classes/kotlin/main/cases/ReflektIndex_*.class)
test -f "${indexes[0]}"
if LC_ALL=C grep -alE 'cases/parent/(Token|Hook)' "${indexes[@]}"; then
    echo 'Child index refers to a private type from its parent package' >&2
    exit 1
fi
test "$(grep -c '^case initialize ' "$folder/oracle.txt")" -eq 12
test "$(grep -c '^case suspend-unit ' "$folder/oracle.txt")" -eq 14
python3 integration/check_number_bounds.py case "$folder/oracle.txt"
grep -Fxq 'case number-default 2' "$folder/oracle.txt"
for part in mutable accept nested method chars bound; do
    test "$(grep -c "^case definite-$part " "$folder/oracle.txt")" -eq 1
done
for owner in Open Closed Maybe Text Concrete Rebound OpenList NonNullList; do
    test "$(grep -c "^case dnn-path ${owner}Arg " "$folder/oracle.txt")" -eq 1
done
test "$(grep -c '^case inherited-array ' "$folder/oracle.txt")" -eq 16
grep -Fxq 'case inherited-array short [null, InvocationTargetException, IllegalArgumentException, 2, 0]' "$folder/oracle.txt"
grep -Fxq 'case nullable-array target [null, InvocationTargetException, IllegalArgumentException, 1, 0, 0]' "$folder/oracle.txt"
grep -Fxq 'case nullable-array bounded [4, null, null, 1, 0, 1]' "$folder/oracle.txt"
grep -Fxq 'case nullable-array wrong-bound [null, IllegalArgumentException, null, 1, 0, 1]' "$folder/oracle.txt"
grep -Fxq 'case nullable-array default [8, null, null, 2, 1, 1]' "$folder/oracle.txt"
grep -Fxq 'case nullable-array wrong-rank [null, IllegalArgumentException, null, 2, 1, 1]' "$folder/oracle.txt"
grep -Fxq 'case nullable-array absent-array [7, null, null, 3, 2, 1]' "$folder/oracle.txt"
grep -Fxq 'case supplied-vararg 2/java.lang.Object[]/1 saved 3' "$folder/oracle.txt"
grep -Fxq 'case method-vararg java.lang.String[]' "$folder/oracle.txt"
grep -Fxq 'case borrowed-constructors wide 10 90' "$folder/oracle.txt"
grep -Fxq 'case borrowed-constructors pair 3 90' "$folder/oracle.txt"
grep -Fxq 'case borrowed-constructors short 6 null' "$folder/oracle.txt"
test "$(grep -c '^case borrowed ' "$folder/oracle.txt")" -eq 24
javap -p -c "$folder/probe/build/classes/kotlin/main/cases/JavaHandleKt.class" > "$folder/java-handle.txt"
grep -Fq 'io/heapy/reflekt/resolution/CallableResolverKt.indexedCallable:' "$folder/java-handle.txt"
for failure in bad-bound bad-vararg; do
    grep -Fxq "case borrowed $failure [IllegalArgumentException, IllegalArgumentException, false, 0, false]" "$folder/oracle.txt"
done
for operation in method wide property getter setter; do
    for cause in IllegalArgumentException NullPointerException ClassCastException IllegalStateException; do
        grep -Fxq "case borrowed $operation [$cause, InvocationTargetException, true, 1, true]" "$folder/oracle.txt"
    done
done
grep -Fxq 'case borrowed bad-method [IllegalArgumentException, IllegalArgumentException, false, 0, false]' "$folder/oracle.txt"
grep -Fxq 'case borrowed bad-setter [IllegalArgumentException, IllegalArgumentException, false, 0, true]' "$folder/oracle.txt"
test "$(grep -c '^case mappedBase ' "$folder/oracle.txt")" -eq 13
test "$(grep -c '^case jvm' "$folder/oracle.txt")" -eq 11
if [[ "$version" = "2.5.0" ]]; then
    test "$(grep -c '^case captured ' "$folder/oracle.txt")" -eq 6
    javap -p -c "$folder/probe/build/classes/kotlin/main/cases/CapturedKt.class" > "$folder/capture.txt"
    grep -q 'indexedContextParameters' "$folder/capture.txt"
    grep -q 'kotlin/reflect/KCallable.getContainer:' "$folder/capture.txt"
    test "$(grep -c '^case owners ' "$folder/oracle.txt")" -eq 1
    test "$(grep -c '^case boundContextProperty ' "$folder/oracle.txt")" -eq 1
fi
test "$(grep -c '^case context ' "$folder/oracle.txt")" -eq 10
test "$(grep -c '^case inheritedContext ' "$folder/oracle.txt")" -eq 42
test "$(grep -c '^context dispatch .* invoked$' "$folder/probe.log")" -eq 40
test "$(grep -Ec '^context flags .* \[false(, false)?\]$' "$folder/probe.log")" -eq 40
missing='context missing [IllegalArgumentException, []]'
grep -Fxq "$missing" "$folder/probe.log"
# Full cannot resolve the erased parent default stubs for these specialized overrides.
test "$(grep -Ec '^context dispatch (OverridingContext|InheritedOverride)\.(render|delayedContext|wide) KotlinReflectionInternalError$' "$folder/oracle.log")" -eq 6
if [[ $version == 2.4.21 ]]; then
    # Full 2.4.21 reads inherited context optionality from the value parameters at the same indices.
    test "$(grep -c '^context dispatch .* invoked$' "$folder/oracle.log")" -eq 26
    test "$(grep -Ec '^context dispatch .*\.(unnamed|quotedName) IndexOutOfBoundsException$' "$folder/oracle.log")" -eq 8
    test "$(grep -Ec '^context flags ContextBase\..* \[false(, false)?\]$' "$folder/oracle.log")" -eq 8
    test "$(grep -Ec '^context flags .* \[true(, true)?\]$' "$folder/oracle.log")" -eq 24
    test "$(grep -Ec '^context flags .*\.unnamed \[true, IndexOutOfBoundsException\]$' "$folder/oracle.log")" -eq 4
    test "$(grep -Ec '^context flags .*\.quotedName \[IndexOutOfBoundsException\]$' "$folder/oracle.log")" -eq 4
    grep -Fxq 'context missing [base:null:5, [default:null, default:5, render]]' "$folder/oracle.log"
else
    test "$(grep -c '^context dispatch .* invoked$' "$folder/oracle.log")" -eq 34
    test "$(grep -Ec '^context flags .* \[false(, false)?\]$' "$folder/oracle.log")" -eq 40
    grep -Fxq "$missing" "$folder/oracle.log"
fi
test "$(grep -c '^case suspended-accessor ' "$folder/oracle.txt")" -eq 2
test "$(grep -c '^case collection-parents [a-z]* \[true, true, true\]$' "$folder/oracle.txt")" -eq 11
grep -Fxq 'case collection-raw [[BeanContext, BeanContextChild, Any, Collection, Iterable, DesignMode, Visibility], true, [true, true]]' "$folder/oracle.txt"
grep -Fxq 'case collection-literal [true, true, true, true, true, false]' "$folder/oracle.txt"
test "$(grep -c '^case mutable-cast ' "$folder/oracle.txt")" -eq 10
test "$(grep -c '^case context-property ' "$folder/oracle.txt")" -eq 8
test "$(grep -c '^case property-keys ' "$folder/oracle.txt")" -eq 8
test "$(grep -c '^case context-access ' "$folder/oracle.txt")" -eq 2
test "$(grep -c '^case erased-accessor ' "$folder/oracle.txt")" -eq 2
# The stdlib-only runtime reports IllegalAccessException directly. Full wraps it.
for module in oracle probe; do
    if [[ $module == oracle ]]; then access=IllegalCallableAccessException; else access=IllegalAccessException; fi
    grep -Fxq "context-property denied [$access, $access, $access]" "$folder/$module.log"
    # Reflekt isolates access grants on a fresh lookup. Full reuses the same handle.
    if [[ $module == oracle ]]; then view='111, true, kotlin.Unit'; else view='000, denied, denied'; fi
    for name in secret privateExtension; do
        grep -Fxq "context-access denied $name [$access]" "$folder/$module.log"
        grep -Fxq "context-access independent $name [$view]" "$folder/$module.log"
    done
done
test "$(grep -c '^case Sample' "$folder/oracle.txt")" -eq 24
test "$(grep -c '^case shape' "$folder/oracle.txt")" -eq 23
grep -Fxq 'case receiver-types [true, false, false, true, true]' "$folder/oracle.txt"
grep -Fxq 'case receiver-property [true, true, true, true]' "$folder/oracle.txt"
for owner in MarkedTypes MarkedGeneric MarkedChild; do
    grep -Fxq "case receiver-owner $owner [true, false, true, false, true]" "$folder/oracle.txt"
done
grep -Fxq 'enum entries [LIGHT, DARK]' "$folder/probe.log"
grep -Fxq 'suspend masks [7, 7, 38, 38, 7, 7, 38, 38]' "$folder/probe.log"
grep -Fxq 'revoked defaults [IllegalAccessException, IllegalAccessException, []]' "$folder/probe.log"
grep -Fxq 'revoked defaults [IllegalArgumentException, 9, [default, method]]' "$folder/oracle.log"
grep -Fxq 'case entriesAccessors [(PUBLIC, INTERNAL), (PUBLIC, INTERNAL), (PUBLIC, INTERNAL)]' "$folder/oracle.txt"
error=KotlinReflectionInternalError
grep -Fxq "suspend masks [$error, $error, $error, $error, $error, $error, $error, $error]" "$folder/oracle.log"
if [[ $version == 2.4.21 ]]; then
    grep -Fxq 'enum entries ArrayIndexOutOfBoundsException' "$folder/oracle.log"
    grep -Fxq 'case enumGetters [(PUBLIC, PUBLIC), (PUBLIC, PUBLIC), (PUBLIC, PUBLIC)]' "$folder/oracle.txt"
else
    grep -Fxq 'enum entries [LIGHT, DARK]' "$folder/oracle.log"
    grep -Fxq 'case enumGetters [(PUBLIC, INTERNAL), (PUBLIC, INTERNAL), (PUBLIC, PUBLIC)]' "$folder/oracle.txt"
fi
diff -u "$folder/oracle.txt" "$folder/probe.txt"
for name in hidden secret; do
    grep -Fxq "case checked-identity $name [true, true, true, 2, 1, true, true, false, false]" "$folder/oracle.txt"
done
./gradlew -p "$folder" -Pcompiler="$version" --console=plain :probe:runWithFull > "$folder/probe-full.log" 2>&1 ||
    { cat "$folder/probe-full.log"; exit 1; }
grep '^case ' "$folder/probe-full.log" > "$folder/probe-full.txt"
check_known_differences probe "$folder/probe-full.log"
diff -u "$folder/oracle.txt" "$folder/probe-full.txt"
test "$(grep -c '^case suspend-result ' "$folder/oracle.txt")" -eq 84
grep -Fxq 'case suspend-result echo.default true init;enter;resume;init;=Text(text=default7)' "$folder/oracle.txt"
grep -Fxq 'external type annotations [1, 0, 1]' "$folder/oracle.log"
grep -Fxq 'external type annotations [1, 0, 1]' "$folder/probe-full.log"
grep -Fxq 'external type annotations [0, 0, 1]' "$folder/probe.log"
# A Full implementation on the classpath must not cause equal handles to share access.
for module in probe probe-full; do
    # Neither classpath installs the optional Full fallback adapter for unindexed dynamic queries.
    grep -Fxq 'private dynamic [[UnsupportedOperationException, UnsupportedOperationException], []]' "$folder/$module.log"
    grep -Fxq 'java unindexed [[UnsupportedOperationException, UnsupportedOperationException, UnsupportedOperationException], []]' "$folder/$module.log"
    grep -Fxq 'checked-grant hidden [true, false, false, 1, IllegalAccessException, IllegalAccessException, 1]' "$folder/$module.log"
    grep -Fxq 'checked-grant secret [true, false, false, 7, IllegalAccessException, IllegalAccessException, 0]' "$folder/$module.log"
done
grep -q '^case simpleFacts ' "$folder/oracle.txt"
grep -q '^case simpleHandles ' "$folder/oracle.txt"
test "$(grep -c '^case errors[.]' "$folder/oracle.txt")" -eq 484
test "$(grep -c '^case errors[.]access[012][.]' "$folder/oracle.txt")" -eq 94
test "$(grep -c '^case access ' "$folder/oracle.txt")" -eq 6
test "$(grep -c '^case target-error ' "$folder/oracle.txt")" -eq 6
test "$(grep -c '^case class-init ' "$folder/oracle.txt")" -eq 2
test "$(grep -c '^case static-init ' "$folder/oracle.txt")" -eq 90
# Java getDeclaredMethod selects by name and parameters, ignoring a different return type.
javap -p "$folder/probe/build/classes/kotlin/main/cases/staticinit/BrokenDefaultKt.class" > "$folder/file-entry.txt"
for getter in "\$reflekt\$initialize" "access\$\$reflekt\$initialize_"; do
    test "$(grep -Fc " $getter();" "$folder/file-entry.txt")" -eq 1
done
for module in oracle probe probe-full; do
    log="$folder/$module.log"
    test "$(grep -c '^enum entries init ' "$log")" -eq 2
    if [[ $version == 2.4.21 && $module == oracle ]]; then
        grep -Fxq 'enum entries init 0 [ArrayIndexOutOfBoundsException, null, []]' "$log"
        grep -Fxq 'enum entries init 1 [ArrayIndexOutOfBoundsException, null, []]' "$log"
    else
        grep -Fxq 'enum entries init 0 [ExceptionInInitializerError, IllegalStateException, [entries]]' "$log"
        grep -Fxq 'enum entries init 1 [NoClassDefFoundError, ExceptionInInitializerError, []]' "$log"
    fi
done
grep -Fxq 'case enum-default empty 0 []' "$folder/oracle.txt"
grep -Fxq 'case enum-default direct 0 [direct]' "$folder/oracle.txt"
grep -Fxq 'case enum-default inner 0 [direct, inner]' "$folder/oracle.txt"
grep -Fxq 'case enum-default nested true hidden gate [direct, inner, nested]' "$folder/oracle.txt"
test "$(grep -c '^case entry ' "$folder/oracle.txt")" -eq 2
test "$(grep -c '^case entered-ctor ' "$folder/oracle.txt")" -eq 5
test "$(grep -c '^case ctor-origin ' "$folder/oracle.txt")" -eq 16
test "$(grep -c '^case delegate-check ' "$folder/oracle.txt")" -eq 3
test "$(grep -c '^case no-delegate null$' "$folder/oracle.txt")" -eq 2
test "$(grep -c '^case referenced-delegate false java.lang.IllegalAccessException$' "$folder/oracle.txt")" -eq 2
grep -Fxq 'case referenced-delegate true false' "$folder/oracle.txt"
test "$(grep -c '^case .*modality ' "$folder/oracle.txt")" -eq 2
test "$(grep -c '^case arity ' "$folder/oracle.txt")" -eq 18
test "$(grep -c '^case arrays ' "$folder/oracle.txt")" -eq 18
grep -Fxq 'case typed-results [true, 1, 42, null, result]' "$folder/oracle.txt"
test "$(grep -c '^case typed-slot ' "$folder/oracle.txt")" -eq 20
grep -Fxq 'case typed-slot literal.method [8/1, 8/1, 8/1]' "$folder/oracle.txt"
grep -Fxq 'case typed-slot set [null, 1, 8, [receiver, argument]]' "$folder/oracle.txt"
grep -Fxq 'case typed-slot suspend [17/1, 17/1, 17/1]' "$folder/oracle.txt"
grep -Fxq 'case typed-slot wide24 [24/2, 24/2, 24/2]' "$folder/oracle.txt"
grep -Fxq 'case typed-slot forged [IllegalArgumentException/0, IllegalArgumentException/0, IllegalArgumentException/0]' "$folder/oracle.txt"
test "$(grep -Ec '^case typed-wide ordinary[.][a-z]+ \[null, 1, 1, 1\]$' "$folder/oracle.txt")" -eq 2
test "$(grep -Ec '^case typed-wide (literal|indexed)[.][a-z]+ \[ClassCastException, 0, 1, 1\]$' "$folder/oracle.txt")" -eq 6
test "$(grep -c '^case typed-grant ' "$folder/oracle.txt")" -eq 15
test "$(grep -Ec '^case typed-grant [a-z]+ (true|false) true true 1$' "$folder/oracle.txt")" -eq 7
test "$(grep -Ec '^case typed-grant [a-z]+ false true false 0$' "$folder/oracle.txt")" -eq 8
for label in ctor private protected suspend; do
    test "$(grep -Fxc "typed-denied $label IllegalCallableAccessException" "$folder/oracle.log")" -eq 2
    for mode in probe probe-full; do
        test "$(grep -Fxc "typed-denied $label IllegalAccessException" "$folder/$mode.log")" -eq 2
    done
done
test "$(grep -c '^case typed-invoke ' "$folder/oracle.txt")" -eq 478
grep -Fxq 'case typed-invoke inner.null.invoke [null, false, false, 1]' "$folder/oracle.txt"
grep -Fxq 'case typed-invoke inner.fail.invoke [InvocationTargetException, false, true, 1]' "$folder/oracle.txt"
grep -Fxq 'case typed-invoke object.null.invoke [IllegalArgumentException, false, false, 0]' "$folder/oracle.txt"
test "$(grep -Ec '^case typed-invoke ordinary[.](topLevel|unbound|bound|ctor|user) \[[^,]+, true, false, 1\]$' "$folder/oracle.txt")" -eq 25
for operation in declared.zero.invoke inherited.default.invoke literal.invoke binary.invoke indexed.empty.invoke declared.immediate; do
    test "$(grep -Fxc "case typed-invoke $operation [InvocationTargetException, false, true, 1]" "$folder/oracle.txt")" -eq 5
done
test "$(grep -c '^case direct-access ' "$folder/oracle.txt")" -eq 26
grep -Fxq 'case protected-ctor [12, 38, denied, denied, false] [45, 45] [denied, 45] 5' "$folder/oracle.txt"
grep -Fxq 'case direct-kind [property, property, function]' "$folder/oracle.txt"
test "$(grep -c '^case direct-alias ' "$folder/oracle.txt")" -eq 3
for module in oracle probe; do
    if [[ $module == oracle && $version == 2.5.0 ]]; then
        hidden='true, ok'
        visible=true
    else
        hidden='false, denied'
        visible=false
    fi
    grep -Fxq "direct-alias hidden [$hidden]" "$folder/$module.log"
    grep -Fxq "direct-alias secret [$hidden]" "$folder/$module.log"
    grep -Fxq "direct-alias getName [$visible, ok]" "$folder/$module.log"
done
grep -Fxq 'case direct-shadow [raw, raw, raw, public:raw]' "$folder/oracle.txt"
grep -Fxq 'case direct-inherited 20' "$folder/oracle.txt"
grep -Fxq 'case direct-revoke [denied, false]' "$folder/oracle.txt"
grep -Fxq 'direct-revoked [2, 2]' "$folder/oracle.log"
grep -Fxq 'direct-revoked [denied, 1]' "$folder/probe.log"
grep -q '^case evaluation ' "$folder/oracle.txt"
grep -q '^case boundKeys ' "$folder/oracle.txt"
grep -q '^case boundCalls ' "$folder/oracle.txt"
grep -q '^case boundNull ' "$folder/oracle.txt"
test "$(grep -c '^case container ' "$folder/oracle.txt")" -eq 2
test "$(grep -Ec '^case mutable [a-z-]+ (true|false)$' "$folder/oracle.txt")" -eq 101
test "$(grep -c '^case bottom ' "$folder/oracle.txt")" -eq 4
test "$(grep -c '^case scalarAnnotations ' "$folder/oracle.txt")" -eq 1
grep -q '^case annotationSites ' "$folder/oracle.txt"
grep -Fxq 'case createInstance [[InvocationTargetException, IllegalStateException], [InvocationTargetException, IllegalArgumentException], value, [default, body, value]]' "$folder/oracle.txt"
javap -c -p "$folder/probe/build/classes/kotlin/main/cases/"{ScenariosKt,GeneratedKt,TargetFailuresKt,TypedInvocationKt,TypeShapesKt,TypeArityKt,SuspendAccessKt,ContractsKt,BoundParametersKt,AccessorHandlesKt,AccessorAnnotationsKt,DirectConstructionKt,ContextsKt,ContextHierarchyKt,ContextPropertiesKt,ContextAccessKt,ContainersKt,MutableCollectionsKt,JvmTypesKt,InvocationErrorsKt,DirectAccessKt,DirectAccess,SameName}.class > "$folder/probe-bytecode.txt"
if [[ "$version" = "2.5.0" ]]; then cat "$folder/capture.txt" >> "$folder/probe-bytecode.txt"; fi
grep -q 'PropertyAdaptersKt.indexedDelegate:' "$folder/probe-bytecode.txt"
for method in indexedGetter indexedSetter indexedContextParameters; do
    grep -Fq ".$method:" "$folder/probe-bytecode.txt"
done
if grep -E 'kotlin/reflect/(full/|jvm/)|java/lang/reflect/|Class.forName' "$folder/probe-bytecode.txt"; then
    echo "Unexpected reflection in generated program" >&2
    exit 1
fi
providers=("$folder"/probe/build/classes/kotlin/main/cases/ReflektIndex_*.class)
bash integration/checked-body.sh "$folder" none
test -f "${providers[0]}" || { echo 'Missing generated providers' >&2; exit 1; }
grep -aFq 'getDecorated(Ljava/lang/CharSequence;ILjava/lang/String;)Ljava/lang/String;' "${providers[@]}"
grep -aFq 'contextName(Ljava/lang/String;)Ljava/lang/String;' "${providers[@]}"
if grep -aFl "access\$clone" "${providers[@]}"; then
    echo "The JDK cannot host generated accessors for Enum.clone" >&2
    exit 1
fi
grep -aFl 'items(Ljava/lang/Object;)Ljava/util/List;' "${providers[@]}" | grep -vF '$' > /dev/null || {
    echo 'Missing shared reference for an unbounded parameter returning a Kotlin List' >&2
    exit 1
}
echo "Differential tests passed on $version"
