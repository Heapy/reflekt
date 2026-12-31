# Reflection regressions

**Custom type annotations.** [TypeLabels](TypeLabels.kt) queries `findAnnotation` and `hasAnnotation` on an application-defined runtime `@Target(TYPE)` annotation. Full reads all six labels. The standalone index reads none. With Full on the index classpath only the constructor and method parameters expose labels. The property, result, nested nullable list element and concrete parent argument lose theirs. The unannotated return type agrees everywhere. Both K2s reproduced this twice per classpath at `b3864986` and `ea345321` with optional passes enabled and disabled. Clarify support beyond [extension function markers](../../../docs/architecture.md) for Kotlin calls. No mutation credit.

**Nullable nested constructor argument.** [WrapperEntry](WrapperEntry.kt) passes a boxed `Size(Count(5))` or null to a `Size?` constructor. Full throws `IllegalArgumentException` before the body in all six combinations of value and invocation (`call`, `callBy`, typed). Both indexed classpaths enter the body with the supplied argument. The 18 controls agree for `Count?`, non-null `Size` and a nullable wrapper with a nullable inner property. Reproduced twice per classpath at `b3864986` and `ea345321` on both K2s with optional passes enabled and disabled. Check whether Full’s unboxing of a boxed JVM slot should be emulated. Keep this compatibility decision separate from erased generic calls and mutation credit.

**Inferred Java arrays.** [ZoneTypes](ZoneTypes.kt) compares a Kotlin method returning `TimeZone.getAvailableIDs()` with an explicit `Array<String>` and a scalar Java getter. Full reports an invariant array and no nullable marks for both array methods, on both declaring and inheriting classes. The index reports `OUT` on the inferred declaration, then invariant with both array and element marked nullable on the inherited method. Scalar and explicit controls agree. Both indexed classpaths repeated these differences twice on both K2s at `b3864986` and `ea345321` with optional passes enabled and disabled. Compare direct signature generation with `GenericTokens` on a fake override. Test variance and nullability separately. No mutation credit.

**Inherited Java members.** [ThreadMembers](ThreadMembers.kt) reads only the name of the inherited `getStackTrace` method. No thread is started. Full prints `member|getStackTrace`. Both indexed classpaths fail during member enumeration with `IllegalAccessError` on a non-exported JDK annotation (`jdk.internal.reflect.CallerSensitive`). Reproduced twice per classpath at `b3864986` and `ea345321` on JDK 17, both K2s and both optimization modes. Investigate JVM annotation lookup during registration. Compare the package export check in `PortableJvmTokens`. Reading public member names should work without resolving an inaccessible annotation class. Keep this failure outside mutation scoring.

**Member extension order.** [ExtensionOrder](ExtensionOrder.kt) mixes ordinary and extension properties and functions. On 2.4.21 Full lists `[width, alignment, render, append]` but both index classpaths list `[alignment, width, append, render]`. This affects dynamic `members`, dynamic `declaredMembers` and literal `declaredMembers`. On 2.5.0 all three agree on `[render, append, width, alignment]`. Each result repeated in two fresh JVMs at `b3864986` and `ea345321` with optional passes enabled and disabled. Check extension receivers before name sorting within each declared property or function group on the descriptor path of `ReflectionOrder.sortMembers`. No mutation credit.

**Erased value-class parameters.** [NestedValue](NestedValue.kt) prints the argument inside `Rack<T>.place`. With `T = Count`, `Units` wrapping Count or `Units?`, Full passes `5` for the supplied wrapper and `0` for null. Both index classpaths pass the wrapper and a boxed zero (null for `Units?`). A nullable inner property in `Pending` preserves the wrapper and null everywhere. Positional, fully supplied and defaulted calls agree within each path. Reproduced twice per classpath on both K2s at `6c54511f` and `ea345321`, including disabled optimizations at the latter. Inspect conversion into the erased Object slot separately from boxing a generic return. No mutation credit.

**Four inherited defaults.** [WideCounts](WideCounts.kt) forces the wider inherited binder. For `Stock : Bin<Count>`, Full prints `5+7` or `5+5` and both index classpaths print wrappers. The nullable sibling, dependent defaults and evaluation order `bdeacdeabcde` agree. Reproduced twice per classpath on both K2s at `63d2cb69` and `ea345321`, also with optimizations disabled at the latter. Verify both the short dispatch and the inherited binder when fixing erased inputs. No mutation credit.

**Inherited Any annotations.** [InheritedAny](InheritedAny) compares an interface and two abstract descendants. Full 2.5.0 drops the interface annotations on the descendants’ `equals`, its parameter, `hashCode` and `toString`. Full 2.4.21 retains them. The interface and ordinary `match` control agree everywhere. Both index classpaths retained all marks at `5bb30838` and `b3864986`. A separate indexed parent also failed at `6c54511f`. At `23d2d181` only the separate parent agreed with Full on 2.5.0. At `63d2cb69` both module layouts agree on both K2s. Each layout at the last two revisions ran with passes enabled and disabled, twice per runtime classpath. No mutation credit.

**Inherited default method receiver.** On `5bb30838` and `b3864986`, [BridgeDefault](BridgeDefault.kt) queries `Warehouse : Depot<Int>` and supplies a different implementor as receiver. Full prints `rejected|rejected|vendor-3|1`. Both index classpaths print `direct-1|named-2|vendor-3|3` on both K2s, including with all six optional passes disabled on `b3864986`. Each result repeated in two fresh JVMs. At `ff944698`, all three paths agree with Full on both K2s with passes enabled and disabled. A fully supplied call needs the class receiver. The interface default stub accepts the sibling when the optional argument is omitted. No mutation credit.

**Omitted varargs.** On `e808b536` and `ef396648`, `Labels : Rack<String>` inherits `put(vararg items: T)` with `T : CharSequence`. On 2.5.0, omitting the array in `callBy` allocates `CharSequence[]` with Full and `String[]` on both index classpaths. Explicit `String[]` agrees. On 2.4.21 all cases use `String[]`. Each result repeated twice in fresh JVMs. Check whether `KParameter.emptyVararg` should use the JVM declaration component on 2.5.0. No mutation credit.

## Resolved standalone index discrepancy

At `d5010b88` and `2a70705f`, reading the nested `T?` classifier of `Catalog<T : Product>.items(): List<Map<Int, T?>>` skipped initialization of the annotation default on `Product` with the standalone 2.4.21 index. After the format 49 fix at `e808b536`, Full, standalone and index with Full all printed `false|false|true|T` on 2.4.21 and `false|false|false|T` on 2.5.0. Two fresh JVMs per case agreed. A second check including a nullable method variable and nested argument bound also agreed. No mutation credit.

## Reproduce

After the [JDK 17 build](../../compiler_mutation/README.md#run) with `jar` set, run each check separately from the repository root. A mismatch or failed application returns exit 1. Application stderr is preserved.

```bash
PYTHONPATH=integration python3 integration/compiler_oracles/regressions/check_owner.py \
  "$jar" integration/compiler_mutation/build/inputs.json
PYTHONPATH=integration python3 integration/compiler_oracles/regressions/check_owner.py \
  "$jar" integration/compiler_mutation/build/inputs.json OmittedVararg
PYTHONPATH=integration python3 integration/compiler_oracles/regressions/check_owner.py \
  "$jar" integration/compiler_mutation/build/inputs.json BridgeDefault
PYTHONPATH=integration python3 integration/compiler_oracles/regressions/check_owner.py \
  "$jar" integration/compiler_mutation/build/inputs.json BridgeDefault --disable-passes
PYTHONPATH=integration python3 integration/compiler_oracles/regressions/check_owner.py \
  "$jar" integration/compiler_mutation/build/inputs.json InheritedAny
PYTHONPATH=integration python3 integration/compiler_oracles/regressions/check_owner.py \
  "$jar" integration/compiler_mutation/build/inputs.json InheritedAny --disable-passes
PYTHONPATH=integration python3 integration/compiler_oracles/regressions/check_owner.py \
  "$jar" integration/compiler_mutation/build/inputs.json InheritedAny --split-parent
PYTHONPATH=integration python3 integration/compiler_oracles/regressions/check_owner.py \
  "$jar" integration/compiler_mutation/build/inputs.json InheritedAny --split-parent --disable-passes
PYTHONPATH=integration python3 integration/compiler_oracles/regressions/check_owner.py \
  "$jar" integration/compiler_mutation/build/inputs.json NestedValue
PYTHONPATH=integration python3 integration/compiler_oracles/regressions/check_owner.py \
  "$jar" integration/compiler_mutation/build/inputs.json NestedValue --disable-passes
PYTHONPATH=integration python3 integration/compiler_oracles/regressions/check_owner.py \
  "$jar" integration/compiler_mutation/build/inputs.json WideCounts
PYTHONPATH=integration python3 integration/compiler_oracles/regressions/check_owner.py \
  "$jar" integration/compiler_mutation/build/inputs.json WideCounts --disable-passes
PYTHONPATH=integration python3 integration/compiler_oracles/regressions/check_owner.py \
  "$jar" integration/compiler_mutation/build/inputs.json ExtensionOrder
PYTHONPATH=integration python3 integration/compiler_oracles/regressions/check_owner.py \
  "$jar" integration/compiler_mutation/build/inputs.json ExtensionOrder --disable-passes
PYTHONPATH=integration python3 integration/compiler_oracles/regressions/check_owner.py \
  "$jar" integration/compiler_mutation/build/inputs.json ThreadMembers
PYTHONPATH=integration python3 integration/compiler_oracles/regressions/check_owner.py \
  "$jar" integration/compiler_mutation/build/inputs.json ThreadMembers --disable-passes
PYTHONPATH=integration python3 integration/compiler_oracles/regressions/check_owner.py \
  "$jar" integration/compiler_mutation/build/inputs.json ZoneTypes
PYTHONPATH=integration python3 integration/compiler_oracles/regressions/check_owner.py \
  "$jar" integration/compiler_mutation/build/inputs.json ZoneTypes --disable-passes
PYTHONPATH=integration python3 integration/compiler_oracles/regressions/check_owner.py \
  "$jar" integration/compiler_mutation/build/inputs.json WrapperEntry
PYTHONPATH=integration python3 integration/compiler_oracles/regressions/check_owner.py \
  "$jar" integration/compiler_mutation/build/inputs.json WrapperEntry --disable-passes
PYTHONPATH=integration python3 integration/compiler_oracles/regressions/check_owner.py \
  "$jar" integration/compiler_mutation/build/inputs.json TypeLabels
PYTHONPATH=integration python3 integration/compiler_oracles/regressions/check_owner.py \
  "$jar" integration/compiler_mutation/build/inputs.json TypeLabels --disable-passes
```
