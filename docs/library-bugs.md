# Bugs found in dependencies

These are observations from Reflekt's JVM tests on JDK 17. “Both” means Kotlin 2.4.21 and 2.5.0. Versions identify tested combinations only. A passing control on a newer version is recorded alongside the failure. No upstream issue or fix is implied.

## Reproduce

Publish the local fixtures with `./gradlew publishAllPublicationsToFixtureRepository`. Run each affected version separately. The scripts assert the reference result before comparing the generated code. A changed reference result needs investigation even if the implementations now agree.

| Check | Command | Evidence |
|---|---|---|
| Full | `integration/compare.sh 2.5.0` | `build/consumer-2.5.0/{oracle,probe}.log` |
| Lite | `integration/lite.sh 2.5.0` | `build/consumer-2.5.0/lite-{false,true}.log` |
| Reduced cases | `python3 integration/fuzz.py --kotlin 2.5.0 --seed 731 --count 6` on [the tested revision](https://github.com/Heapy/reflekt/blob/9687e5c87d51d2e708bc2ffbbed69b52d353a88c/integration/fuzz/reference.json) | The fixture digest, reference transcript and transformed transcript are pinned together. |

## kotlin-reflect

| ID | Kotlin | Reproducer and observed failure | Control |
|---|---|---|---|
| F1 | 2.4.21 | [Call the static enum entries getter](../integration/scenarios/Contracts.kt) without a receiver. It throws `ArrayIndexOutOfBoundsException`. | Full 2.5.0 and Reflekt return `[LIGHT, DARK]`. |
| F2 | 2.4.21 | [Inspect inherited context parameters](../integration/scenarios/ContextHierarchy.kt). Full reports required contexts as optional or throws `IndexOutOfBoundsException` on `unnamed` and `quotedName`. Omitting a required context can execute defaults with a null argument. | Full 2.5.0 and Reflekt return `false` for all 40 flags checks and reject the missing context before any side effects. |
| F3 | Both | [Omit defaults on a specialized override](../integration/scenarios/ContextHierarchy.kt). Full fails to resolve the erased parent stub for `render`, `wide` and `delayedContext` on both `OverridingContext` and its subclass. All six calls throw `KotlinReflectionInternalError`. | Reflekt resolves the inherited defaults and dispatches to the override. |
| F4 | Both | [Use 32 suspend value parameters](../integration/scenarios/InvocationErrors.kt) with only the final argument omitted. Both `callBy` and `callSuspendBy` throw `KotlinReflectionInternalError` on declared and inherited methods. | Reflekt returns 7 in all four cases. The continuation consumes no default bit. |
| F5 | Both | [Call an inner constructor with 32 defaults](https://github.com/Heapy/reflekt/blob/9687e5c87d51d2e708bc2ffbbed69b52d353a88c/integration/fuzz/Inner32.kt), passing only the enclosing instance. Full throws `KotlinReflectionInternalError` before the first default. | Reflekt evaluates each default once, returning 124 through 155 in order. |
| F6 | Both | [Revoke access](../integration/scenarios/InvocationErrors.kt) after enabling a private function. The omitted-argument path remains callable via the synthetic default method. The witness returns 9 and runs both the default and the body. | Reflekt denies the call before either side effect. Lite reproduces the same discrepancy in [its own test](../integration/lite/src/main/kotlin/InvocationErrors.kt). |

## kotlinx.reflect.lite 1.2.0-RC

All rows reproduce on both Kotlin versions in [LiteBoundary.kt](https://github.com/Heapy/reflekt/blob/9687e5c87d51d2e708bc2ffbbed69b52d353a88c/integration/fuzz/LiteBoundary.kt). The same declarations are evaluated with Full as an independent control. F6 above also applies.

| ID | Operation | Lite observation | Full and generated result |
|---|---|---|---|
| L1 | Inherit `choose(String)` and `choose(Token)`, with or without a String override | Only one member remains. With an override, selecting the Token overload fails and an ambiguous lookup evaluates the receiver. | Two methods. The Token overload returns 7. Ambiguity fails before evaluating the receiver. |
| L2 | Compare the reflected parameter classifier of `add(Int)` with the Lite mirror of the primitive class | Unequal | Equal |
| L3 | Inspect `Parent<V>.identity(V): V` inherited via `Parent<String?>` | Both classifiers and both nullability flags disagree with the applied type. The invocation still works. | Both types are `String?`. |
| L4 | Omit a defaulted String and empty Int vararg via `callBy` | `NotImplementedError` before the default | One default evaluation, then the call with an empty array |
| L5 | Invoke an inner constructor with a host, with and without its optional value | `IllegalArgumentException` before the body in both cases | Default value 9, explicit value 5 |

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

**D1 · Compiler Plugin DevKit 0.2.3, Gradle 9.9.4, both versions.** Changing `kotlin.compiler.plugin.devkit.pluginId` in place leaves the previous package's generated entry point. Restoring the contaminated cache in a clean checkout puts eight bootstrap classes in the compiler JAR instead of four. [CompilerCacheTest](../testkit/src/test/kotlin/CompilerCacheTest.kt) changes the ID, relocates the project and checks both generated JARs. Run `./gradlew --no-build-cache -p testkit test --tests testkit.CompilerCacheTest -Pcompiler=2.5.0`. The [workaround](../compiler/build.gradle.kts) cleans only generated entry points in the task's declared outputs before regeneration.

**G1 · Kotlin Gradle Plugin, both versions, Gradle 9.9.4.** In parallel builds sharing a Gradle home the finish service intermittently logged `Error while creating finish file: Comparison method violates its general contract!`. The stack ends in `findV2FusFilesByBuildId` at line 125 in 2.4.21 and 142 in 2.5.0. The comparator rereads modification times while sorting profile files. One disappearing file suffices to reproduce the exception. The original build logs do not identify which file changed.

[ProfileRace.java](../integration/upstream/ProfileRace.java) calls the real KGP method with 32 in-memory file entries. It sorts successfully with stable timestamps and when one file is missing throughout. Making the same entry disappear after 54 timestamp reads triggers the error. Run on JDK 17 with `KGP` pointing to the tested `kotlin-gradle-plugin-<version>-gradle96.jar` and `GRADLE_HOME` to an unpacked Gradle 9.9.4 distribution.

```sh
java -cp "$KGP:$GRADLE_HOME/lib/*:$GRADLE_HOME/lib/plugins/*" integration/upstream/ProfileRace.java
```

Use a separate writable `GRADLE_USER_HOME` per parallel build. A shared read-only dependency cache can still supply artifacts.

## Compiler representation differences

* Both K2 versions expose a binary annotation array default as an IR vararg of `Array<out Any>`. Reflekt restores the declared type and element type before copying the default. [The history test](../integration/query-history.sh) exercises `Layer` after reloading the dependency. A different IR representation alone does not establish a Kotlin language failure.
* On both versions without any plugin, compile `Label(val value: String = "ok")`, `Layer(val entries: Array<Label> = [Label()])` as annotations and a client creating both. Recompile only the client with the first output on its classpath. Both executions return `[ok, ok]` and the client's top-level class is identical. The generated default constructors lose a line entry at bytecode offset 6. [The comparison](../integration/query-history-classes.gradle.kts) checks the exact owners, descriptors and offsets.
* Both versions of `GroupingMessageCollector` collapse identical diagnostics at one location. For `++uses` the getter runs twice. The [recognition test](../integration/recognition.py) checks for `get`, `set`, `get #2` at identical coordinates in REPORT and STRICT.
