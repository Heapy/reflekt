# Bugs found in dependencies

These are observations from Reflekt's JVM tests on JDK 17. “Both” means Kotlin 2.4.21 and 2.5.0. Versions identify tested combinations only. A passing control on a newer version is recorded alongside the failure. No upstream issue or fix is implied.

## Reproduce

Publish the local fixtures with `./gradlew publishAllPublicationsToFixtureRepository`. Run each affected version separately. The scripts assert the reference result before comparing the generated code. A changed reference result needs investigation even if the implementations now agree.

| Check | Command | Evidence |
|---|---|---|
| Full | `integration/compare.sh 2.5.0` | `build/consumer-2.5.0/{oracle,probe}.log` |
| Lite | `integration/lite.sh 2.5.0` | `build/consumer-2.5.0/lite-{false,true}.log` |
| Frozen dependencies | `integration/binary-members.sh 2.5.0` | Both application binaries run with and without the compile-only JAR. |
| Reduced cases | `python3 integration/fuzz.py --kotlin 2.5.0 --seed 731 --count 6` with [pinned transcripts](../integration/fuzz/reference.json) | The fixture digest, reference transcript and transformed transcript are pinned together. |

## kotlin-reflect

| ID | Kotlin | Reproducer and observed failure | Control |
|---|---|---|---|
| F1 | 2.4.21 | [Call the static enum entries getter](../integration/scenarios/Contracts.kt) without a receiver. It throws `ArrayIndexOutOfBoundsException`. | Full 2.5.0 and Reflekt return `[LIGHT, DARK]`. |
| F2 | 2.4.21 | [Inspect inherited context parameters](../integration/scenarios/ContextHierarchy.kt). Full reports required contexts as optional or throws `IndexOutOfBoundsException` on `unnamed` and `quotedName`. [Inherited and overridden context properties](../integration/binary-members/Frozen.kt) and their getters throw the same exception on `isOptional` and `callBy`. Positional reads and setters work. Omitting a required context can execute defaults with a null argument. | Full 2.5.0 and Reflekt return `false` for all 40 flags checks and reject the missing context before any side effects. |
| F3 | Both | [Omit defaults on a specialized override](../integration/scenarios/ContextHierarchy.kt). Full fails to resolve the erased parent stub for `render`, `wide` and `delayedContext` on both `OverridingContext` and its subclass. All six calls throw `KotlinReflectionInternalError`. | Reflekt resolves the inherited defaults and dispatches to the override. |
| F4 | Both | [Use 32 suspend value parameters](../integration/scenarios/InvocationErrors.kt) with only the final argument omitted. Both `callBy` and `callSuspendBy` throw `KotlinReflectionInternalError` on declared and inherited methods. [Context parameters](../integration/compiler_oracles/Masks.kt) also count toward the failing 32- and 64-bit boundaries, including on member extensions. | Reflekt returns 7 in all four original cases. The [standalone top-level function](../integration/upstream/Mask32.kt) prints 3 directly and fails via `callSuspendBy(emptyMap())`. Separate declared, inherited and overriding probes fail at 32 and 64 value parameters and pass at 1, 2, 30, 31, 33, 63 and 65. Ordinary non-suspend `callBy` passes at 1, 32 and 64. |
| F5 | Both | [Call an inner constructor with 32 defaults](../integration/fuzz/Inner32.kt), passing only the enclosing instance. Full throws `KotlinReflectionInternalError` before the first default. | Reflekt evaluates each default once, returning 124 through 155 in order. |
| F6 | Both | [Revoke access](../integration/scenarios/InvocationErrors.kt) after enabling a private function. The omitted-argument path remains callable via the synthetic default method. The witness returns 9 and runs both the default and the body. | Reflekt denies the call before either side effect. Lite reproduces the same discrepancy in [its own test](../integration/lite/src/main/kotlin/InvocationErrors.kt). |
| F7 | Both | [Create a list type](../integration/upstream/ForeignKType.kt) via `List::class.createType` with a `KType` delegated to `typeOf<String>()`. Creation succeeds. Comparing the result to `typeOf<List<Any>>()` throws `ClassCastException` in `ReflectTypeSystemContext.getType`, which expects the internal `KotlinTypeMarker`. | With a native `String` type argument the same comparison returns `false`. Compile and run this file with only stdlib and Full. |
| F8 | Full 2.4.21 | [Read a member extension’s generic parameters](../integration/upstream/GenericGetter.kt). Both the regular and reified property report `T`, but both getters report an empty list. | Compile with either K2 build, then run that bytecode with matching stdlib and Full pairs. Only the runtime version matters. Full 2.5.0 preserves `T` and its reified flag on both getters. |
| F9 | Both | [Invoke the defaulted primary constructor of a JVM value class](../integration/upstream/InlineDefault.kt). The parameter is optional, yet both `createInstance()` and `callBy(emptyMap())` throw `KotlinReflectionInternalError` with “This callable does not support a default call”. | Compile the file with matching stdlib and Full, without the plugin. Direct construction and the equivalent regular class return 9. An explicit `call(7)` returns 7. |
| F10 | Both, also Lite 1.2.0-RC | [Read an object's `@JvmField`](../integration/upstream/ObjectField.kt). The property reports one instance parameter. Both `call(Fields)` and `callBy` with that parameter throw `IllegalArgumentException`, while `call()` reads 7. | A regular property and both indexed adapters accept the advertised receiver. To run the same source with Lite, import `kotlinx.reflect.lite.jvm.kotlin`. |
| F11 | Both | [Replace an argument](../integration/upstream/StarArguments.kt) of `typeOf<Pair<*, *>>()` using Java `List.set` or a Kotlin cast. The hash changes. Full shares this type, so the write also changes a second result. [Clearing the inputs to `createType`](../integration/upstream/CreateTypeLists.kt) removes both arguments and annotations from the result. | Run the first file in fresh JVMs with and without Full. With stdlib alone only the first result changes. Run the second with Full. Treat returned lists as read-only. For an independent native Full type pass unmodifiable snapshots to `KClass.createType`. |
| F12 | Both | [Pass an explicit null](../integration/scenarios/ValueArguments.kt) to a non-null `Id` backed by `Int` using `call` or `callBy`. Full passes zero to the target, bypassing the `require(value > 0)` initializer. | A nullable `Id?` stays null. Reflekt preserves both observations. |
| F13 | Both | [Invoke private top-level functions and property getters](../integration/upstream/PrivatePart.kt) in a multifile class. Both `call()` and granting `isAccessible` throw `KotlinReflectionInternalError`. | Remove both file annotations. Full denies access with `IllegalCallableAccessException`, then returns 42 and 43 after the grant. Keep reflectively accessed private declarations in an ordinary file. |
| F14 | 2.5.0 | [Read the visibility of the synthetic enum entries getter](../integration/upstream/EnumVisibility.kt) through `staticProperties` and through `Shade::entries`. Full reports `INTERNAL` for the discovered getter and `PUBLIC` for the reference. Both properties are public. | Compile with either K2 build. Full 2.4.21 reports both getters as `PUBLIC`. The distinction follows the Full version at runtime. |
| F15 | Both | [Compare inherited array classifiers to equal type literals](../integration/upstream/ArrayClassifier.kt) on `Child : Parent<String>`. Full 2.5.0 reports `Object[]` for `Array<String>`. Full 2.4.21 reports `String[]` for `Array<in String>`. For `<U : T> bounded(Array<U>)` inherited via `Parent<Int>`, Full 2.5.0 reports the primitive `int[]` classifier with one type argument. | Both literals report `String[]` and `Object[]` respectively. Full 2.4.21 reports boxed `Integer[]` for the method parameter. Crossing both compilers, stdlibs and Full versions isolates the classifier differences to Full. When [calling with omitted varargs](../integration/scenarios/ArrayArguments.kt), Full 2.5.0 passes `Object[]` for `String` and throws `IllegalArgumentException` for `U : Int`. Full 2.4.21 and Reflekt pass `String[]` and `Integer[]`. For [a `CharSequence` bound](../integration/compiler_oracles/regressions/OmittedVararg.kt), Full 2.5.0 passes `CharSequence[]` when omitted. Explicit calls and both Reflekt paths use `String[]`. |
| F16 | Both | [Invoke a suspend function returning a nullable value class](../integration/upstream/NullableSuspend.kt) through `KFunction<*>`. For an immediate null result, `callSuspend` and `callSuspendBy` both produce `Token(text=null)`, although `text` is non-nullable. | Direct calls return null. Both reflection paths also return null when the function suspends before returning. |
| F17 | Both | [Invoke an override of a generic suspend function](../integration/upstream/SuspendOverride.kt) returning a reference-backed value class. On immediate completion both Full calls (`callSuspend`, `callSuspendBy`) throw `IllegalArgumentException: argument type mismatch` with a `String` field. With an `Any` field they return `Payload(data=Payload(data=bridge))`. | Direct calls and calls through the generic parent return a single box. All eight K2, stdlib and Full combinations reproduce both failures through `members`. The [deferred case](../integration/scenarios/SuspendResults.kt) works. |
| F18 | 2.5.0 | Compile [the two parents](../integration/upstream/OrderBase.kt) and [the abstract child](../integration/upstream/OrderCase.kt) in separate modules. In 16 fresh JDK 17 processes pass one integer from 0 through 15 to `frozen.OrderCaseKt`. With either compiler, Full 2.5.0 returned the internal method first 9 times and the public one first 7 times. Only prior JVM identity hash requests varied. Full 2.4.21 returned one public method in all 32 controls. This is an ordering limitation. The API promises a collection. Compare repeated Kotlin names by physical signature and keep duplicates. |
| F19 | 2.5.0 | [Enumerate inherited methods with an array in a type parameter bound](../integration/upstream/ArrayBounds.kt). Both a forward reference and a self reference throw `UninitializedPropertyAccessException` in `KTypeParameterImpl.getUpperBounds` while Full computes array erasure. | Full 2.4.21 resolves the two components as `Number` and `Comparable`. Running both K2 outputs against both stdlib and Full versions independently isolates the failure to Full 2.5.0. |
| F20 | 2.4.21 | Compile and run [InheritedWriter.kt](../integration/upstream/InheritedWriter.kt) without Reflekt. When an interface declaring a `val` precedes its implementation by a class declaring a `var`, Full reports a mutable property but throws `KotlinReflectionInternalError` on setter invocation. Reversing the parents writes successfully. All four combinations of compiler and stdlib 2.4.21/2.5.0 reproduce this with Full 2.4.21. Full 2.5.0 selects a read-only property for interface-first order. Reflekt preserves a working setter for the 2.4 mutable view. |
| F21 | Both | Run [HiddenRepeatable.kt](../integration/upstream/HiddenRepeatable.kt) with Full. Reading two instances of a private annotation throws `InvocationTargetException`. The JVM proxy for the synthetic container cannot access the annotation class (`IllegalAccessError`). On 2.4 the [same scan](../integration/minimal/src/main/kotlin/Main.kt) can fail while reading public annotations on a parameter. | Both versions read a single private annotation and repeated public annotations. Reflekt also returns both private instances in declaration order and keeps indexed parameter keys when Full cannot read the container. |
| F22 | 2.5.0 | Compile [JavaBounds.java](../integration/binary-members/JavaBounds.java) before [BoundChild.kt](../integration/binary-members/BoundChild.kt) and run `frozen.BoundChildKt` with Full. For both descendants of `JavaBounds<String>`, method bounds `R extends T`, `R extends List<T>` and `R extends Comparable<? super T>` retain the parent's `T`. The ordinary return type resolves to `String`. | Full 2.4.21 and Reflekt on both targets resolve all three to `String`. Both versions resolve the Kotlin parent and preserve recursive references to `R`. |
| F23 | 2.5.0 | Compile [RawParent.java](../integration/binary-members/RawParent.java) and [LocalRaw.java](../integration/binary-members/LocalRaw.java) before [RawArrays.kt](../integration/binary-members/RawArrays.kt). Run `frozen.RawArraysKt 2.5.0-oracle` with Full. Through a raw parent, even the parameter and result of `String[] texts(String[])` report `Any?` as their component. An explicit `Object` argument preserves `String`. | Full 2.4.21 and Reflekt on both targets preserve the raw JVM components `String`, `Number` and `Object` (Kotlin `Any`). All three methods return their input by identity through positional and named calls. |
| F24 | 2.4.21 | Pass [RelayArrays.kt](../integration/binary-members/RelayArrays.kt) and [LocalBounded.java](../integration/binary-members/LocalBounded.java) to `kotlinc`, then compile the Java file against that output. Run `frozen.RelayArraysKt 2.4.21-oracle` with Full. Through raw `LocalBounded<N extends Number>`, `T?` and the component of `Array<Number?>` report `Number?`, but the component of `Array<T?>` loses its question mark. | An explicit `Number` preserves all three question marks. Full 2.5.0 reports `Any?` for both raw array components (F23). Reflekt preserves `Number?` for all three types on both versions. Direct, positional and named calls accept the same array containing null. |
| F25 | 2.5.0 | Compile [FieldSlots.kt](../integration/binary-members/FieldSlots.kt) without Reflekt and run `frozen.FieldSlotsKt 2.5.0-oracle` with Full. For `var limited = 2` with `private set`, the setter parameter is named `value` but reading its annotations throws `KotlinReflectionInternalError` with `Unsupported parameter owner`. The JVM class has a field and no setter method. | Full 2.4.21 and Reflekt on both targets return an empty list. A private setter with an explicit body exposes its parameter annotation. The failure follows Full across all eight pairings of compiler, stdlib and Full versions. |
| F26 | Both | Compile [ArrayFactory.kt](../integration/upstream/ArrayFactory.kt) with Full and run `ArrayFactoryKt` with `-Dfull=true`. Both factories keep the `String[]` classifier and compare equal to `typeOf<Array<*>>()` in both directions, with different hash codes. | Run the same bytecode with stdlib alone and omit the flag. The classifier stays `String[]` and equality is false in both directions. Crossing both K2 and stdlib versions isolates the difference to the presence of Full. Reflekt preserves the active factory's classifier and equality. |
| F27 | Both | [Invoke `ValueStore<T>.echo` through `CodeStore : ValueStore<Id>`](../integration/scenarios/InheritedValues.kt). Full returns `Id(7)` but stores the underlying `Integer` in the generic field. The next Kotlin read of `codes.saved!!.value` throws `ClassCastException`. | Reflekt passes the wrapper into the erased method. The stored class is `Id` and the read returns 7. The [comparison](../integration/consumer-evidence.sh) requires both results on JDK 17 and 25. |
| F28 | Both | In [the same fixture](../integration/scenarios/InheritedValues.kt), Full returns a non-null `Label(value=null)` from `OptionalNameStore.echo(null)`. Calling the inherited suspend method `CodeStore.later` with omitted defaults and an explicit null returns the integer 0. | Reflekt returns null and `Id(value=0)` respectively. The suspend body observes all four defaults in both paths. |
| F29 | Both | [Pass `Nested(Id(5))` to `NestedStore.read(Nested?)`](../integration/scenarios/InheritedValues.kt). Full rejects the valid argument with `IllegalArgumentException` before entering the method. It checks the intermediate `Id` and passes an integer to a JVM method expecting `Nested`. | Kotlin and Reflekt return 5. The inherited generic setter accepts the wrapper and null, and rejects an integer or the inner `Id` before the write on both engines. |
| F30 | 2.5.0 | In [the same fixture](../integration/scenarios/InheritedValues.kt), call `TokenStore.pair` with the second argument omitted. Full raises `KotlinReflectionInternalError` reporting that the callable does not support a default call. | Full 2.4.21 and Reflekt on both K2 versions execute the method once. |
| F31 | 2.4.21 | [Remove an annotation default under a compiled parameter](../integration/annotation-replacement.sh). Calling the function succeeds, but `KParameter.annotations` throws `InvocationTargetException` wrapping `IncompleteAnnotationException` before the caller reads the missing element. | Full 2.5.0 and both indexed versions return the annotation and report `IncompleteAnnotationException` on element access. |
| F32 | Both | [Place `@JvmStatic` on an object property’s getter, setter or both](../integration/scenarios/StaticAccessors.kt). `call` and `callBy` on the static accessor throw `IllegalArgumentException`. On 2.5.0 an unbound static getter throws `ArrayIndexOutOfBoundsException` instead. Failed writes leave the original value. | Typed reads and writes work. Indexed positional and named calls also preserve the value and update the same field. `@JvmStatic` on the property works in all three paths. |
| F33 | 2.4.21 | [Remove the component class of an array return type](../integration/binary-members/MissingSignatures.kt). Reading the classifier throws `StackOverflowError`. | The same query for a missing scalar returns `null`. Both indexed queries report `null` for the unavailable classifier. |
| F34 | 2.5.0 | [Remove a method’s type parameter bound](../integration/binary-members/MissingSignatures.kt). Listing an unrelated method by name throws `KotlinReflectionInternalError`. Reading an absent return classifier throws the same error. | Full 2.4.21 and both indexed versions keep the name and receiver key readable. Invoking the sibling still fails with `NoClassDefFoundError` caused by `ClassNotFoundException`. |

## kotlinx.reflect.lite 1.2.0-RC

L1–L5 and L9 reproduce on both Kotlin versions in [LiteBoundary.kt](../integration/fuzz/LiteBoundary.kt). The same declarations are evaluated with Full as an independent control. F6 above also applies.

| ID | Operation | Lite observation | Full and generated result |
|---|---|---|---|
| L1 | Inherit `choose(String)` and `choose(Token)`, with or without a String override | Only one member remains. With an override, selecting the Token overload fails and an ambiguous lookup evaluates the receiver. | Two methods. The Token overload returns 7. Ambiguity fails before evaluating the receiver. |
| L2 | Compare the reflected parameter classifier of `add(Int)` with the Lite mirror of the primitive class | Unequal | Equal |
| L3 | Inspect `Parent<V>.identity(V): V` inherited via `Parent<String?>` | Both classifiers and both nullability flags disagree with the applied type. The invocation still works. | Both types are `String?`. |
| L4 | Omit a defaulted String and empty Int vararg via `callBy` | `NotImplementedError` before the default | One default evaluation, then the call with an empty array |
| L5 | Invoke an inner constructor with a host, with and without its optional value | `IllegalArgumentException` before the body in both cases | Default value 9, explicit value 5 |
| L6 | [Map a field to a Kotlin property](../integration/lite/src/main/kotlin/MethodFixture.kt) when a member extension with the same name is declared first | Both Kotlin versions return the extension. It has two parameters and a null `javaField`. Calling it with just the owner throws `IllegalArgumentException`. | Both declaration orders return the one-parameter property. Its `javaField` is the input field and calling it reads the stored value. |
| L7 | Map static [fields of a named companion](../integration/lite/src/main/kotlin/MethodFixture.kt) declared on the enclosing class | Both Kotlin versions miss the plain field and select unrelated extension, computed or inherited properties on a name collision. The inherited property maps back to the field but reads 3 from an instance. A direct lookup on the companion finds `plain` with null `javaField` and throws `KotlinReflectionInternalError` on invocation. | Calling with the companion reads 9, 10, 11 and 12. All four properties map back to their fields. |
| L8 | [Invoke with value class arguments](../integration/lite/src/main/kotlin/ValueArguments.kt) using `call` and `callBy` | On both Kotlin versions, Lite accepts the raw JVM value and rejects the Kotlin wrapper for non-null `SmallId(Int)` and `Payload(String)`. Null for `SmallId` fails before the body. | Full and rewritten Lite accept the wrapper and reject raw values. See F12 for explicit null. All three accept a boxed nullable `SmallId?`. |
| L9 | Inspect [primary and secondary constructors](../integration/fuzz/LiteBoundary.kt) of a generic Kotlin class on both K2 versions | The class exposes `T` but each constructor reports an empty `typeParameters` list. [Lite sources](https://repo.maven.apache.org/maven2/org/jetbrains/kotlinx/kotlinx.reflect.lite/1.2.0-RC/kotlinx.reflect.lite-1.2.0-RC-sources.jar) return `emptyList()` in `ConstructorDescriptorImpl.kt` lines 68–69. | Indexed constructors expose the class parameter, including recursive `Comparable<T>` bounds. [Partial tables](../integration/lite/src/main/kotlin/ReturnTypes.kt) on generic abstract, sealed and inner classes retain Lite’s empty list. |
| L10 | [Invoke a suspend member returning a value class](../integration/lite/src/main/kotlin/SuspendResults.kt) with `callSuspend` on both Kotlin versions. | Lite returns the raw string on immediate completion, and the wrapper after suspension. A primitive-backed value class always returns the wrapper. | Rewritten Lite returns the wrapper on both paths. |
| L11 | [Resume an erased JVM tail call](../integration/lite/src/main/kotlin/SuspendResults.kt) returning non-null `Unit` with a platform null on both Kotlin versions. | Lite returns null after suspension. Immediate completion returns `Unit`. | Full and rewritten Lite return `Unit` on both paths. |
| L12 | Compare the last constructor parameter’s classifier with the first class type parameter for [`OpenBox<T>`, `AbstractBox<T>`, `SealedBox<K>` and `OuterBox.Inner<I>`](../integration/lite/src/main/kotlin/ReturnTypes.kt). | Original Lite compares them unequal on all four. Full compares them equal on both Kotlin versions. | Rewritten Lite agrees with Full for the indexed open class. The other three use Lite’s constructor table and preserve its identity behavior. |

## Java annotation proxies

**J1 · Equality after removing a default.** With [a frozen Java client](../integration/upstream/annotation-equality.sh), load two instances of `@Text` that omit `value` and one that specifies it. Replace only the annotation JAR, removing the default. Reading the omitted field raises `IncompleteAnnotationException`. Comparing either incomplete annotation with the other or with the explicit one raises `NullPointerException`. Reversing the latter comparison returns `false`. Changing the default to a different string and restoring the original JAR both restore equality.

| Liberica JDK | Incomplete instance compared with itself |
|---|---|
| 8u514 | `NullPointerException` |
| 11.0.33.1, 17.0.21.1, 21.0.13.1, 25.0.5.1 | `true` |

Run `integration/upstream/annotation-equality.sh` with JDK 17 on `PATH`. Optional arguments are paths to `java` executables. The script compiles one Java 8 client and verifies its SHA-256 before every run. Kotlin and Reflekt are absent.

**JDK3 · Reading an annotation while its enum constant is under construction.** In [EnumReentry.java](../integration/upstream/EnumReentry.java), `Mode.A` reads its own annotation value through `Host.class`. On Liberica 8u514, 11.0.33, 17.0.21, 21.0.13 and 25.0.5 the proxy throws `EnumConstantNotPresentException` both during initialization and afterwards. An untouched class carrying the same annotation returns `A`. Reflekt rejects the incomplete read before publishing metadata, so a later lookup can retry.

```sh
mkdir -p build/upstream
javac --release 8 -d build/upstream integration/upstream/EnumReentry.java
java -cp build/upstream EnumReentry
```

## Compiler and build tooling

**JVM1 · K2 JVM inliner, both versions.** Compile these files separately with ordinary Kotlin and no compiler plugins. Put the library output on the client classpath.

```kotlin
// Library.kt
package api
annotation class Label(val value: String = "old")
inline fun scan(transform: (String) -> String) = transform(Label().value)
```

```kotlin
// Client.kt
import api.scan
fun main() = println(scan { "$it-ok" })
```

```sh
kotlinc Library.kt -d library.jar
kotlinc Client.kt -classpath library.jar -d client.jar
```

The second compilation fails in `AnonymousObjectTransformer` with `Lambda, SAM or anonymous object should have only one constructor`. Passing `"old"` explicitly still fails while the declaration has a default. On both versions, moving construction into a non-inline `@PublishedApi internal fun makeLabel() = Label()` or removing the declared default and supplying the argument lets the client print `old-ok`.

**JVM2 · K2 JVM line numbers in synthetic classes, both versions.** Save `annotation class Tag(val value: Int = 7)` in `Api.kt` and the following two lines in `Client.kt`.

```kotlin
fun make() = Tag(9)
fun main() = println(make().value)
```

```sh
kotlinc Api.kt Client.kt -d together
kotlinc Api.kt -d api
kotlinc Client.kt -classpath api -d separate
for dir in together separate; do
    javap -p -l "$dir"/'ClientKt$annotationImpl$Tag$0.class'
done
```

Both programs print `9` and `ClientKt.class` matches byte for byte. Only the joint build records line 2 at offset 6 in the synthetic default constructor. That line belongs to `main`, outside the constructor call. The same difference affects string, enum, class literal, nested annotation and array defaults, including empty arrays. Removing `= 7` gives identical class files. The [incremental comparison](../integration/query-history-classes.gradle.kts) exercises the generated path.

[Constant references](../integration/upstream/constant-reference.sh) also change debug positions. Run the script with the Kotlin version. After a comment edit in the client of a top-level `const val`, the generated `::CODE` getter maps line 3 to bytecode offset 2 instead of 0. Only one byte of the class changes. A clean rebuild restores the original mapping. Every build prints 42.

**JVM4 · K2 drops array dimensions from binary annotation defaults, both versions.** Run [annotation-dimensions.sh](../integration/upstream/annotation-dimensions.sh) with matching `kotlin` and `kotlinc` on PATH. With the declaration and client compiled together, `Marker().type` is `Array<Visible>::class`. Compiling the client against the JAR returns `Visible::class` instead. Both dimensions of a nested array and the dimension of `Array<String>` disappear. The separately compiled constructor also returns `Any::class` for both `Array::class` and `Array<Array<Any>>::class`. The primitive `IntArray` and all seven values read from the JVM annotation on `Sample` remain correct.

**JVM5 · K2 changes explicit annotation arguments on delegated members, both versions.** Run [annotation-delegation.sh](../integration/upstream/annotation-delegation.sh) with matching `kotlin` and `kotlinc` on PATH. Compile `Service` and `Delegate(service: Service) : Service by service` together, then compile the delegate against a separate interface JAR. Only the second delegate loses the array dimensions on the method, parameter and getter. Both `Visible[]` and `Visible[][]` become `Visible`, and `Integer[]` becomes `int`. The interface retains all three types and `int[]` survives everywhere. This case uses explicit values throughout.

**JVM6 · K2 changes a generated interface bridge annotation after a comment edit, both versions.** Run [annotation-bridge.sh](../integration/upstream/annotation-bridge.sh) with JDK 17 and Gradle 9.9.4. The project applies only the Kotlin JVM plugin. In `DISABLE` and `ENABLE`, the clean `Other.getLabel(int)` carries `Array<Byte>::class`. Editing only `Other.kt` changes the annotation value from `[Ljava/lang/Byte;` to `B`. The build report must show only the implementor recompiled. In `NO_COMPATIBILITY` neither build emits the bridge. Inspect the class files, dumps and Kotlin reports in `build/upstream-bridge-<version>/`.

A clean build also shows JVM6 across a JAR boundary. Run [annotation-archive.sh](../integration/upstream/annotation-archive.sh) with matching `kotlin` and `kotlinc` on JDK 17. Compiling `Contract` and `Client` together preserves `String[][]` on both methods. Compiling the same `Contract` to a JAR first leaves `String[][]` on the interface but copies `String` to the `Client.fetch()` bridge. Full 2.4.21 still reads `String[][]` for the inherited function. Full 2.5.0 reads `String` from the bridge.

**JVM7 · K2 changes callable-reference owners in multifile classes, both versions.** Run [multifile-references.sh](../integration/upstream/multifile-references.sh) with `2.4.21` or `2.5.0`. This plain Kotlin project uses no Reflekt libraries or compiler plugin. A clean compilation points function and property references at the package-private `Bundle__PartKt`. Creating either reference from a different package throws `IllegalAccessError`. After a comment-only edit in both clients, K2 uses the public `Bundle` facade. Cross-package access succeeds, but the new references compare unequal to references created in the unchanged part. Rebuilding cleanly restores both original results. Keep references to private declarations scoped to their file part.

**JVM8 · Inferred `Nothing` skips JVM overrides of `equals` and `hashCode`, both versions.** Compile [BottomOverride.kt](../integration/upstream/BottomOverride.kt) with plain Kotlin. Calls through `Any` print `[Inferred, null, null]` and `[Explicit, equals, hashCode]`. `javap -s Inferred Explicit` shows `java.lang.Void` for the inferred methods and no bridges for the primitive JVM descriptors. Declare `Boolean` and `Int` explicitly when an override only throws. Otherwise tests can miss accidental calls to user equality or hashing.

**JVM9 · K2 permits a nullable element in a non-null list view, both versions.** Compile [JavaCapture.kt](../integration/upstream/JavaCapture.kt) with ordinary Kotlin and run with matching kotlin-reflect. K2 accepts returning `ArrayList<out Number?>` as `List<Number>` without a cast. Full agrees. Reading the null element as a number throws `NullPointerException`. The output is `true`, `false`, `false`, `false`, `NullPointerException`. An invariant argument, a Kotlin interface and a Kotlin subclass of the same Java list all reject the conversion. Keep the read type nullable when consuming such projections.

**JVM10 · K2 copies the first context annotation to a binary extension receiver, both versions.** Compile [ContextLibrary.kt](../integration/upstream/ContextLibrary.kt) and [ContextClient.kt](../integration/upstream/ContextClient.kt) separately without compiler plugins.

```sh
cd integration/upstream
kotlinc ContextLibrary.kt -d ../../build/jvm10/library
kotlinc ContextClient.kt -classpath ../../build/jvm10/library -d ../../build/jvm10/app -Xdump-directory=../../build/jvm10/dumps -Xphases-to-dump-before=JvmUpgradeCallableReferences
javap -v -classpath ../../build/jvm10/library api.Contract
```

The JVM getter for `empty` has `@Mark("key")` only on parameter zero. Before the first JVM lowering the child’s fake override also carries it on the extension receiver. An explicit `@receiver:Mark("own")` on `marked` survives correctly. Inspect the extension receiver in the IR dump and compare it with parameter one of the corresponding getter in the class file.

**D1 · Compiler Plugin DevKit 0.2.3, Gradle 9.9.4, both versions.** Changing `kotlin.compiler.plugin.devkit.pluginId` in place leaves the previous package's generated entry point. Restoring the contaminated cache in a clean checkout puts eight bootstrap classes in the compiler JAR instead of four. [CompilerCacheTest](../testkit/src/test/kotlin/CompilerCacheTest.kt) changes the ID, relocates the project and checks both generated JARs. Run `./gradlew --no-build-cache -p testkit test --tests testkit.CompilerCacheTest -Pcompiler=2.5.0`. The [workaround](../compiler/build.gradle.kts) cleans only generated entry points in the task's declared outputs before regeneration.

**G1 · Kotlin Gradle Plugin, both versions, Gradle 9.9.4.** In parallel builds sharing a Gradle home the finish service intermittently logged `Error while creating finish file: Comparison method violates its general contract!`. The stack ends in `findV2FusFilesByBuildId` at line 125 in 2.4.21 and 142 in 2.5.0. The comparator rereads modification times while sorting profile files. One disappearing file suffices to reproduce the exception. The original build logs do not identify which file changed.

[ProfileRace.java](../integration/upstream/ProfileRace.java) calls the real KGP method with 32 in-memory file entries. It sorts successfully with stable timestamps and when one file is missing throughout. Making the same entry disappear after 54 timestamp reads triggers the error. Run on JDK 17 with `KGP` pointing to the tested `kotlin-gradle-plugin-<version>-gradle96.jar` and `GRADLE_HOME` to an unpacked Gradle 9.9.4 distribution.

```sh
java -cp "$KGP:$GRADLE_HOME/lib/*:$GRADLE_HOME/lib/plugins/*" integration/upstream/ProfileRace.java
```

Use a separate writable `GRADLE_USER_HOME` per parallel build. A shared read-only dependency cache can still supply artifacts.

**G2 · Kotlin Gradle Plugin 2.4.21 and 2.5.0, Gradle 9.9.4.** In a JVM project with `kotlin { abiValidation() }` and a single public class, running `updateKotlinAbi checkKotlinAbi` in one invocation fails task validation. The checker reads the API dump written by the update task without a declared ordering dependency. Reproduced without Reflekt. Run `updateKotlinAbi` separately, inspect the diff, then run `checkKotlinAbi`. CI should only check the committed dump.

**G3 · Kotlin Gradle Plugin 2.4.21 uses a deprecated Native attribute in Gradle 9.9.4.** On macOS ARM64 with JDK 17, create an empty `settings.gradle` and this `build.gradle` without Reflekt.

```groovy
plugins { id 'org.jetbrains.kotlin.multiplatform' version '2.4.21' }
kotlin { macosArm64() }
```

`gradle --no-daemon --warning-mode=fail help` fails because `KotlinNativeBundleArtifactsTypes` is an enum that does not implement `Named`. A reused daemon can suppress the warning. The same command passes with Gradle 8.14.4 or with KGP 2.5.0 on Gradle 9.9.4. The [release rehearsal](../integration/release.py) checks this diagnostic in a fresh process and uses Gradle 8.14.4 for the 2.4.21 Native publication.

**G4 · Dokka 2.3.1 emits broken links to an internal supertype.** Use Gradle 9.9.4 and Kotlin JVM 2.5.0. Apply Dokka to the root and a JVM subproject `:core`, then aggregate it with `dependencies { dokka(project(":core")) }`. Compile these two sources without Reflekt.

```kotlin
// Modifiers.kt
package example.internal
internal interface ClassModifiers { fun has(flag: Int): Boolean }
public enum class ClassOperation { IS_DATA }
```

```kotlin
// TypeEntry.kt
package example
public class TypeEntry : example.internal.ClassModifiers {
    override fun has(flag: Int): Boolean = flag > 0
}
```

`:core:compileKotlin :dokkaGeneratePublicationHtml` succeeds. Both `core/example/index.html` and `core/example/-type-entry/index.html` link to the absent `core/example.internal/-class-modifiers/index.html`. Removing the public enum leaves an unresolved span instead. Keep internal state out of the public hierarchy and run the site link check before deployment.

**G5 · Kotlin/Native host diagnostic and build status disagree.** On [the Intel macOS runner](https://github.com/Heapy/reflekt/actions/runs/52390079929/job/162052142087), publish the portable catalog with Gradle 8.14.4, JDK 17 and Kotlin 2.4.21. The configuration log reports `e: ❌ Deprecated Kotlin/Native Host` for `macos_x64`. Gradle exits successfully after 67 tasks. With [Kotlin 2.5.0 and Gradle 9.9.4](https://github.com/Heapy/reflekt/actions/runs/52390079929/job/162052141527) the host is unsupported. Gradle again reports success even though Kotlin disables publication. The host restrictions are intentional. A successful exit cannot establish a clean compiler log. The [publication check](../integration/release/test_process.py) rejects this combination. Use an Apple Silicon host for Native publication and keep the Intel JVM compatibility checks.

## JDK serialization

**JDK1 · A queued serialization descriptor can retain a closed class loader.** [SerializationQueue.java](../integration/upstream/SerializationQueue.java) writes the class token of a child-loaded type and forces soft-reference collection while the class is still live. The loader remains reachable after close and 40 subsequent GC requests. A JDK 17 heap dump traces the path from `ObjectStreamClass$Caches.localDescs` through its reference queue to `ClassCache$CacheRef.type` and the defining loader. Another `ObjectStreamClass.lookup(String.class)` drains the queue. The control releases the loader before GC or skips serialization.

Liberica 11.0.33.1+5, 17.0.21.1+5, 21.0.13.1+5 and 25.0.5.1+5 all printed `false` before the lookup and `true` afterwards. This reproducer uses only the JDK. GC timing outside this setup can differ.

```sh
mkdir -p build/upstream
javac --release 11 -d build/upstream integration/upstream/SerializationQueue.java
java -XX:+ClassUnloading -XX:-DisableExplicitGC -XX:SoftRefLRUPolicyMSPerMB=0 -cp build/upstream SerializationQueue
```

## JDK concurrency

**JDK2 · A throwing interrupt hook can leave a contended lock held.** [InterruptRestore.java](../integration/upstream/InterruptRestore.java) interrupts a queued thread and waits for it to park again before unlocking. During acquisition, `ReentrantLock.lock()` restores the interrupt by calling the thread's overridden `interrupt()` while it owns the lock. A throwing override prevents `lock()` from returning, so the caller never enters its normal `try/finally`. The probe detects ownership in an outer catch and releases the lock.

Liberica 8.0.514.0+5, 11.0.33.1+5, 17.0.21.1+5, 21.0.13.1+5 and 25.0.5.1+5 each reproduced this five times. The nonthrowing control returned with the interrupt flag set and released the lock. This JDK-only case depends on a custom thread overriding `interrupt()`. Reflekt must keep application callbacks outside registry locks.

```sh
javac --release 8 -d build/interrupt integration/upstream/InterruptRestore.java
java -cp build/interrupt InterruptRestore
```

## Kotlin and JVM representation differences

**JDK4 · Competing argument conversion failures.** [ConversionOrder.java](../integration/upstream/ConversionOrder.java) passes `null` for an `int` and `3` for a `boolean` to a constructor and a static method. Both reject the call with `IllegalArgumentException` before entering the body. Hashing one unrelated object in a fresh JVM changed the reported causes from `ClassCastException` and no cause to two `NullPointerException`s on Liberica 21.0.13.1+5 (macOS ARM64). Liberica 25.0.5.1+5 reversed the two outcomes. Temurin 25.0.5.1+2 on Linux x64 also produced both outcomes in 24 runs. JDK 17 consistently left both causes empty. The [conversion tests](../integration/scenarios/static/ConversionFailures.kt) compare exact cause types for single failures and for repeated unboxing of the same type.

```sh
javac -d build/conversion integration/upstream/ConversionOrder.java
for n in 0 1; do java -cp build/conversion ConversionOrder "$n"; done
```

**JVM3 · Arrays exposed by constructed annotations, both versions.** [AnnotationArrays.kt](../integration/upstream/AnnotationArrays.kt) compares a Kotlin constructor call with the same annotation read from a class using Java. Mutating the returned `IntArray`, `Array<String>` or `Array<Leaf>` changes the constructed instance and its hash. The input `IntArray` changes too. The JVM proxy preserves its original fields and hash. Neither exposes mutable storage for `Array<KClass<*>>`. A generated replacement for reading declared annotations needs the proxy behavior.

```sh
kotlinc integration/upstream/AnnotationArrays.kt -d arrays
kotlin -classpath arrays AnnotationArraysKt
```


* Both K2 versions expose a binary annotation array default as an IR vararg of `Array<out Any>`. Reflekt restores the declared type and element type before copying the default. [The history test](../integration/query-history.sh) exercises `Layer` after reloading the dependency. A different IR representation alone does not establish a Kotlin language failure.
* Both versions of `GroupingMessageCollector` collapse identical diagnostics at one location. For `++uses` the getter runs twice. The [recognition test](../integration/recognition.py) checks for `get`, `set`, `get #2` at identical coordinates in REPORT and STRICT.
