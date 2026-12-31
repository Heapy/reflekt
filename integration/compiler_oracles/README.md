# Targeted compiler audit

For automatic selection from the current compiler inventory, see [sharding alternative inputs](alternatives.md).

Use this supplement to investigate a crash or a missing observation in the [paired campaign](../compiler_mutation/README.md). It recomputes the full inventory for the control JAR. Select exact IDs from its body rows. Numeric positions can move between builds.

Prepare `mutationInputs` and the compiler JAR as described in the paired campaign. Supply a fresh output directory for each run. The two example requests use ABI 27 IDs. Look up replacements in the current inventory when an ID changes.

```sh
python3 -m unittest discover -s integration -p 'test_compiler*.py'
python3 integration/compiler_audit.py --jar "$jar" --out build/check-boundaries \
    classes=02181c7b037820cae8badc8d,30c7399d57ee438250f63c26 \
    hidden=065f079f3e5285a161f14faf,0da0db2b7d79aa19543b1547
```

| Profile | Observable contract |
| --- | --- |
| exact-lookup | Disable both lookup passes. Select unique methods and properties beside reified siblings on included and excluded classes. Preserve overload rejection, visits to every candidate and all five fallback warnings. |
| java-arrays | Check inherited Java arrays, wildcards, recursive bounds and vararg identity without Full. Check the variance of inferred Java arrays inside Kotlin lists and matrices through ordinary and generic parents. |
| array-bounds | Substitute one- and two-dimensional arrays into an inherited method bound. Compare JVM classifiers for the bound, parameter and result, including a projected nested array, and verify that the innermost type belongs to the method. |
| java-bounds | Check variance and type variable identity in two inherited Java method bounds. Compare the first argument with the bound variable, then verify the return type and invoke the identity method. |
| platform-types | Track marked nullability across Java arrays, bounds and a Kotlin superclass. Check variance when only the parameter is an array, nullable replacements, boxed number calls and primitive widening. |
| numeric-slots | Reject a Byte for boxed Java and Kotlin integer parameters by position and name, including enhanced, nullable, generic and definitely non-null parameters. |
| erased-gauges | Check boxed Byte and Short values passed through an inherited Int signature, a setter and an omitted default. Compare projected components of omitted and supplied varargs under Any? and CharSequence bounds. Use direct Kotlin for omitted arrays on Full 2.5.0 ([F15](../../docs/library-bugs.md)). |
| kotlin-relays | Read Kotlin declarations through Java parents. Preserve written question marks, erase methods only on raw paths and invoke with a named null argument. |
| text-relays | Compare parameter and result nullability for a concrete String through Kotlin, Java and a further Kotlin subclass. Pass null by name and check nested list identity by position. |
| raw-types | Compare raw Java collections, a raw superclass and an explicit `Object` argument. Check wildcards, nested arrays, erased method variables and invocation after a Kotlin relay. |
| projection-views | Compare declared and inherited projection variance with the matching Full version. Include a second substitution in method bounds and distinguish Kotlin, mutable and explicit Java lists behind one JVM descriptor. |
| stock-levels | Read and write through inherited generic property accessors. Check the stored value and accessor entries on a sibling receiver, with both a class and its subclass as lookup owners. |
| stamp-methods | Compare inherited and explicit Any signatures, a toString overload and K2-specific modality. Call each on a legitimate instance and an unrelated Int using named arguments. |
| parcel-rates | Compare rejection before initialization for a value class with rejection after initialization for a numeric reference and a bounded type parameter. Check zero, boxed, omitted and nullable slots and the side effects of an inherited generic method. |
| dispatch-orders | Supply both, one or neither optional argument to a generic interface method. Compare sibling and parent receivers through class bridges and JVM defaults. Check explicit null, dependent defaults and the order of method entries. |
| depot-routes | Compare a generic interface default through a compatibility bridge, its subclass and a class using JVM defaults directly. Check receiver types and every method entry on positional and named calls. |
| courier-calls | Join an abstract superclass and generic interface in both orders. Check receiver restrictions, body effects, renamed equality parameters and binary annotation retention on inherited methods. |
| method-owners | A frozen caller checks overloads, accessors, parameters and overrides in both parent orders. Cover an abstract superclass through two generations and a generic interface `val` with a bridge to a superclass `var`. Normalize only the exact Full result for the selected Kotlin line. |
| ticket-keys | Compare generic overrides specialized to Int, built-in Number and CharSequence methods and an inner constructor with ordinary Kotlin references. Check map lookup, symmetric equality, hashes and positional calls. |
| facade-keys | Compile two parts of one public JVM facade. Match binary references to generated provider entries in both directions, including hash lookup, then invoke a renamed overload, its sibling and an extension. |
| source-keys | Compare a returned property, mutable property and extension with independently compiled references to the public facade. Read, write and invoke them, including renamed accessors. |
| catalog-keys | Use a separate caller’s references as map keys for generated members. Check equality in both directions, hashes and lookup across internal and suspend methods, bounded owners, value classes and JVM records. |
| menu-registry | A frozen custom adapter compares generated member lists with Full across private declarations, internal members behind Java parents and public overrides. The [public provider API](../../docs/migration.html) distinguishes unavailable groups from empty lists and an absent primary constructor from an incomplete table. |
| generic-registry | Compare overloaded generic methods and declared properties through a frozen consumer. Distinguish the three class variables from two method variables with dependent bounds in both parameters and return types. Check variance, projections, nullability and missing entries. |
| print-registry | A frozen reader compares all functions with typed annotation queries, excluding generic and suspend functions from typed results. Check invocation, object identity, concrete class flags and optional constructor parameters. |
| route-order | Compare signatures, visibility and positions with Full. Keep the name sequence from `members` and order declared overloads with `declaredMembers` because Full 2.5 can swap a same-name function and property across JVMs. Include three context slots, private and mutable extensions and a nullable suspend default. Resolve a sealed hierarchy through a frozen reader and compare direct parents, generic substitutions, the companion and a class annotation with Full. Distinguish nested extension function arguments from ordinary ones with the same JVM interface. Compare varargs, optional parameters and runtime type annotations on direct, nested and explicitly projected arguments. |
| route-registry | Compile the reader once without the plugin. Compare the generated provider's declared method and property queries with Full, including overloads, meta-annotations, binary retention, placement, mutability, suspension and type filters. |
| archived-annotations | Read an unindexed interface from a separate JAR. Check array dimensions on properties in `DefaultImpls`, getters and five overloads with annotated parameters. Distinguish `Unit` and `Unit?` returns, nullable array components and nullable arrays in both JVM slots. |
| flag-board | Resolve two inherited extension properties by receiver. Their getters return boxed Unit. Check distinct array ranks on the getter and its receiver parameter. |
| transfers | Resolve overloaded abstract binary methods with boxed integer and long array arguments. Check each callable’s modality and the rank and component of each method and parameter annotation. |
| extension-annotations | Read an unindexed binary interface through inherited overloads, getters and a setter. Check array ranks, parameter names and separate context, receiver and value annotations, including unannotated receivers. |
| supplier-types | Reverse two Java parents with covariant returns and follow a Kotlin relay. Read the selected scalar, list, array and generic signatures. |
| method-parameters | Read setter names and annotations across retention levels, visibility changes, delegates and overrides. Distinguish missing JVM methods from private methods and setter annotations from argument annotations. Compile and run without Full. |
| member-contract | Compare complete named signatures for a generic class and its inherited members, including constructor bounds, default and vararg flags, annotations on each accessor and parameter, and enum statics. Only the exact getter visibility expected for [F14](../../docs/library-bugs.md#kotlin-reflect) is normalized. |
| channels | Exclude generic owners from the index. Compare the erased parent chain and the typed paths of ordinary and extension callbacks. Preserve explicit projection and nullability in direct and transitive queries. |
| receiver-types | Distinguish extension callbacks from ordinary functions of the same JVM shape. Inspect constructor and optional arguments, property accessors, nested types and inherited signatures, then invoke a callback. |
| definite | Follow a definitely non-null type through a constructor, defaulted method, list element and inherited supertype. A nullable integer bound still uses a boxed JVM slot and rejects a `Short`. |
| wide-signature | Invoke a function with eight 64-argument generic parameters. Every nested array type, nullable component, parameter position and use of the method type variable must survive signature partitioning. |
| static-orders | Call bound JVM static methods with a recording argument map. Compare enum initialization with map reads and method entry for plain, nullable and unboxed defaults. |
| pickup | Query two excluded classes from a separate compilation. A private sibling can initialize before the named companion. A later one stays cold, and an absent companion requires a complete traversal. |
| freight | Enumerate overloaded functions on an excluded binary class, then a property sharing its name with inherited overloads. Check cold name and companion reads, annotation initialization order and member counts on repeat. |
| store-providers | Query companions through KClass values. Observe a private sibling's parent before the companion, defer later siblings and read all children if there is no companion. |
| stock | Read bound properties before inspecting getter parameters. Track enum initialization through a nested interface argument, a direct and indirect superclass, a standard library parent and a repeated lookup. |
| service-discovery | Separate cold name and instance queries from class flags, inherited members, companion discovery and construction using observable enum initialization order. |
| post-arguments | A plain call must leave both enum types cold. Read the unannotated last parameter, verify the earlier arguments initialize in order, and invoke the top-level function with omitted values. |
| manifests | Reject omitted required arguments, then retry with nested maps and lists. Check when type arguments with enum defaults initialize and when the optional count is computed. |
| admissions | Contrast a typed constructor call, inspection of a binary-only marker and repeated reflective calls. Check the first initialization of annotated parameter classifiers and an erased generic bound. |
| batch-fields | Compare bound getters with SOURCE and BINARY markers. Check initialization of private and public backing field annotations in declaration order. Check that field annotations stay off the property and a second getter read has no side effects. |
| gate-settings | Read a getter with a binary marker on five owners. Track enum initialization from a getter, setter, parameter and property. Compare a static object setter with companion and ordinary properties before reading each annotation. |
| station-labels | Read bound getters on companions and their enclosing classes or interfaces. Check when enum annotations initialize on moved backing fields, constants, exposed fields, static methods, getters and setter parameters. |
| mail-annotations | Call two methods before reading bound getter and setter parameter annotations. Check when each owner's method, constructor and input enums initialize, then verify the values and the write. |
| enum-layers | Read class and property annotations separately. An explicit empty array inside a nested annotation still initializes the enum in the overridden default. Check each initialization boundary and the returned arrays. |
| release-parents | Add a superinterface and annotate plain binary parents. Check transitive parents, dispatch, annotation initialization order and dynamic data, final and abstract flags for a client, a Number subtype, a data class and an enum with an abstract member. |
| published-types | Reuse that replacement with a bound getter whose name is overloaded. Check nested type arguments in a second getter, an annotated local type and an inherited binary parent. Repeating the first call must leave the event list unchanged. |
| release-marks | Add enum defaults to two previously empty binary annotations. Read bound accessors separately and check when each enum initializes, including a nested array default. |
| schema-update | Compile the caller against the original indexed annotation, then run with only a separately compiled replacement. Check added defaults, field order and equality of hash codes. |
| offer-page | Compare the first and repeated read of omitted, empty and overridden enum defaults with the local JVM’s reflected method order. Check that the explicit argument initializes last. |
| parcel-order | Read a method annotation twice. Check that the omitted nested enum array initializes before the explicit enum and that both reads agree. |
| invoice-defaults | Replace an indexed library after compiling the caller. Check new enum defaults, the changed count and the explicit empty array. Invoke a newly added generic method on two old subclasses. Distinguish zero and null for explicit and defaulted quantities. |
| hub-upgrade | Expand a marker and reorder nested annotation fields in a replacement library. Compare hash codes with fresh values and check that explicit arguments and empty arrays survive while omitted nested defaults update. |
| live-policy | Recompile a dependency after compiling an annotation query. Empty arguments must stay empty while the current defaults initialize both enums. Check the caller’s public report and require a clean replacement. |
| market-local, market-refresh | Read an explicitly empty method annotation before an omitted argument on a different class. The first read must initialize the enum exactly once. Compare the same caller built with the declaration or against an older library with an empty default. |
| projected-keys | Compare star projections of a bounded generic class and an inner class with `typeOf` in both equality directions and as map keys. Check the distinct public warnings for `KClass` and `KClassifier` receivers with Full present. |
| array-roles | Check defensive array copies, the JVM return type of a class-array getter and enum initialization on an empty override. Compare declared enum members and inherited visibility and modality, including protected `clone`. |
| generic-key | Read and invoke a generic member extension getter without Full. Its expected type parameter comes from the declaration because Full 2.4.21 omits getter parameters. |
| reified | Compare reification on an extension property and a function. Check all 17 calls and eight fallback sites, a JVM field and object and companion receivers. |
| product | Read annotations on a product and on its KClass. Only the class queries may contribute to REPORT. Verify the source and signature of any spurious warning on the application calls. |
| dispatch-views | Read one property directly and through its getter as KProperty1.Getter, KFunction and KCallable. Compare public warnings at all three calls and objectInstance for a singleton and an ordinary class. |
| shelf | Resolve bound getters in a different order from their declarations. Observe enum initialization in annotations on a map key, nested nullable value, list element and unrelated result before and after repeated calls. |
| mixer | Check constant, late-initialized, operator and infix flags. Mutate the same property through three accessor types and compare each public warning with the signature at its source position. |
| owned | Only `KClass.isFinal` is a reflection query. Read a registry's own `members` and `call`, then print a wrapped failure's `cause`. Even a receiver in `java.lang.reflect` can expose ordinary properties. |
| migration | A service discovers handlers while Full is still installed. Match seven explicit operations against the public call count and source warnings. A change in the internal lowering strategy alone earns no credit. |
| module | A query in another file reads nested and sealed classes plus an internal array annotation. Two same-arity constructors test signature ambiguity against Full parameter subtyping. |
| java-owners | A Callable and a Runnable share mutable state. Verify their JVM supertypes, invocation order and a platform no-argument constructor with no fallback installed. |
| java-history | Rename a Kotlin method behind an unchanged Java superclass. Compare literal and indexed queries, invoke the renamed method, and verify public fallback warnings independently for the initial build, ancestor edit, query refresh and clean rebuild. |
| header-history | Give a marker on the superclass of a private nested class an enum default. Compare companion discovery after the edit with a clean rebuild and verify both source invalidations. |
| retention-history | Change an annotation from binary to runtime retention. Compare the unchanged consumer’s annotation count after incremental compilation with a clean rebuild. A separate annotated class and changed constant confirm the refresh ran. |
| restricted | Protected inherited properties and three extensions with restricted access need complete lists. Check KProperty2, two primary constructors and non-public supertypes against Full. Pin each fallback warning to its call. |
| binary-slots | A separate producer owns an annotation default containing a private array type and an overloaded method with one private candidate. Recheck that candidate, a unique lookup and the warning for each site. |
| compound | Distinguish dropped and consumed increments, duplicate getter labels, Java method discovery and invocation, and a caught exception accessor. |
| spelling | Read repeated nested defaults inside an inline query, preserving defensive array copies and the JVM spelling of escaped characters, strings and non-finite numbers. |
| creator-rows | Compile indexed owners before their reader. Distinguish a private overload with required arguments from one with defaults. Check constructor visibility, nested classes, companions and ambiguity. |
| publish-order | Record file and class initialization, defaults, finally blocks and dispatch. The first call must enter only the requested operation, even beside a no-argument function with side effects. |
| delivery-draft | Exercise four omission patterns for a constructor and four for its method. Distinguish an explicit null, a string and other payloads. Compare dependent results and class initialization order separately. |
| static-receiver | Invoke an object's JVM static method with an explicit argument and an omitted default. A null or unrelated receiver must be rejected before the default or the body runs. |
| shelf-views | Compare declared and inherited groups on owners with a private extension, a reified method or a generic property. Check each fallback site. With optional passes off, the ordinary property query on Desk also needs fallback. |
| unindexed-members | Compare ordinary and extension properties, overloaded methods and the single and multiple constructor paths on excluded classes. Only the delegated and restricted properties need fallback. |
| job-index | Store the single constructor, constructor list, declared members and direct parents of an excluded class in a heterogeneous registry. Compare sorted names, kinds and collection nesting with Full. Keep JVM fallback available and check for unexpected warnings. |
| delivery-labels | Require `value=` beside an explicitly empty enum array in either JVM member order. Check default initialization, symmetric equality, hash agreement and lookup with a Kotlin-created key. |
| histogram-keys | Write through primitive annotation array copies. Recheck the values, JVM spelling, signed zero, NaN, equality and key lookup with a distinct key of equal hash. |
| annotation-keys | Use reflected annotations as map keys. Check equality in both directions, hash agreement with Kotlin constructors, array order, defensive copies and JVM-specific spelling of nested names and class arrays. |
| transit-labels | Check scalar and array rendering of enums with an overridden string form, nested class literals and a nested marker. Compare to the executing JDK's spelling on either side of JDK 19. |
| dispatch | An ordinary member named invoke, a public extension of that name and a private helper require distinct diagnostic decisions. Check exact argument types and call sites. |
| bridges | Unbounded, singly bounded and multiply bounded method parameters, numeric widening, inherited defaults, object static receivers, constant properties and inline, external, operator and infix method flags. |
| links | Exclude a child of a plain library from the index. Inspect transitive parents and generic substitution, inherited name selection, local and binary factories, singleton identity, and exactly-once cast arguments. Validate the public call count even when the member predicate is fused. |
| accessors | Private get and set, access revocation, extension properties, a lazy delegate with counted effects and lateinit metadata. |
| abstract | Distinguish abstract, required and inaccessible constructors. Check each owner’s modifiers through dynamic tokens and all ten public warnings. Changes to normalized constructor exceptions never qualify. |
| binary-layout, indexed-layout | Read nested defaults from plain and indexed libraries. Check initialization after an empty override, defensive copies, all explicit column names and enum values, and the rank and identity of each array literal. |
| column-labels | Read a binary annotation with nested defaults from nine declarations in one owner. Check getter, setter and parameter arguments separately, including primitive and boxed array types. |
| binary-arrays | A plain dependency supplies grouped annotation defaults. Read primitive, boxed and nested class-literal dimensions after a defensive copy, then check an explicit override. |
| scope | Exact and prefix filters select nested classes, a partial companion, top-level declarations, marker interfaces and collection-typed methods. |
| marker-edges | Compare member sets across empty, private-only, mixed, public and inherited interfaces. Private metadata on the superclass makes unsafe table reuse visible in REPORT. |
| factory-keys | Bind local and dependency factories with Full available. Check private and different-arity alternatives, public overloads with a shared domain, and the precise diagnostics for each call. |
| command-factory | Cross-check DSL discovery by annotation, supertype and name. Bind a typed constructor, defaults, a map and a resolver. Compare all results and the public call total when ordinary DSL bodies can complete without lowering. |
| stored | Recompile queries against indexed class files. Distinguish private extension properties, a reified method and a private constructor. Verify six fallback warnings, four safe lookups and one callable name across member categories. |
| private-table | A second invocation sees a class with private constructors, nested declarations, functions and extension properties. Check all 28 call sites, including owners with just one hidden extension. A private property must leave a function-only query clean and vice versa. |
| chart-labels | Read annotations after a second compilation. Two 540-element arrays fit separately but span the list budget together. Verify every tick on both reads, the enum default between them and when that enum initializes. |
| payload | An array of 1,025 elements and two halves of the same sequence cross the metadata budget. Literal and indexed reads preserve every element plus the methods before and after the oversized record. |
| creation | A plain external library includes public, required and competing private constructors. Literal creation must distinguish required private arguments from omitted defaults. |
| creation-full | The same dependency and calls with the production fallback installed. A regression that requires missing metadata in the minimal runtime can separately expose an incorrect constructor decision and warning here. |
| rejections | Reject a mandatory argument at either end and ambiguous defaultable constructors, including a private overload. A denied private owner must run neither its initializer nor its default. |
| defaults | Check private array components, overridden nested enum defaults, defensive copies, visibility and enum statics. Invoke a second enum’s typed lookup with an invalid argument and then a valid one. Check initialization before rejection and exact fallback warnings. |
| generic | F-bounded class and method type parameters, declaration and use-site variance, a nullable generic matrix, star projections, and distinct Nothing and Void tokens. |
| slots | Inherited, anonymous and quoted contexts keep their names and parameter order. Full inspects the slots and calls the getter. Ordinary Kotlin evaluates omissions because of [F2](../../docs/library-bugs.md). |
| dsl-owners | Preserve calls on a computed Reflekt receiver and on an unrelated API named classOf. Check three public fallback warnings and the event order alongside a literal Reflekt lookup. |
| class-queries | Read class facts, constructors, generic supertypes, annotations and companion objects through the generated index. Verify all 17 sites and the three public fallback warnings. Disable folding, direct invocation and query specialization for this input. |
| bindings | With Full available, enumerate declared members on local classes, extensions, contextual properties, an enum, an inner class and a generic owner. Verify the public warning for the generic lookup and the six safe lookups. |
| facts | Isolate one non-default fact per owner. Read annotations from seven declaration sites and verify that retrieving a lazy delegate leaves it cold. |
| local-rows | Check same-file access to a private class annotation. Compare direct and relayed inheritance where each parent delegates the opposite category. Only the two incomplete relays and the abstract constructor lookup need fallback. |
| detached-rows | Index only the children. Inherited generic members stay local. Private runtime annotations on a function, parameter, property, getter or setter require the absent parent's metadata. Match member names to Full and pin each warning. |
| parent-rows | Compile origins, children and queries in three rounds. Private annotations delegate rows to binary parents. Compare twelve results with Full and four REPORT warnings across missing parents, an unindexed marker and incomplete intermediate method or property groups. |
| binary-arguments | Query a plain library with inherited generic methods and annotated properties. Record successful calls on a foreign receiver, writes and erased conversions. Require each caught exception to match its argument role. A different failure rejects the run. |
| internal-paths | Resolve overloaded internal methods and inherited properties through a binary Java subclass. Record the discovered count separately from both calls. Use the indexed Kotlin contract when discovery is incomplete. Check public overrides and 16 fallback warnings. The local declared function stays warning-free with either optimization setting. |
| parent-shapes | Compare JVM class order across raw interfaces and a package-private parent. Verify both public warnings for the hidden type and the safe transitive lookup on the raw interface. |
| hierarchy | Compare direct and transitive class and type views of a diamond, including nullable generic arguments, implicit Any, nested classes and sealed children. |
| packet-edges | Check implicit Any beside two interfaces, nested type substitutions across two generations and private sealed children. |
| keys | Use ordinary references as map keys for indexed callables. Check symmetric equality and matching hashes on primitive, boxed, generic, collection, renamed and JVM record signatures. |
| aliases | Preserve a custom single lookup and its side effect, a renamed member property, a non-local return and the difference between inherited and declared methods. Reject mismatched constructor predicates and captured names. |
| actions | Build a command registry from declared members, extension receivers, constructor parameters, visibility, modifiers and varargs. Exclude inherited methods. Keep an override with an inherited default and both nullable and non-null value class defaults in the value parameter list. |
| intersections | Compare inherited operator and infix flags in both parent orders and through a subclass. Check visibility, invocation and five public warnings against a plain calculator and an unrelated method. |
| access-grants | Compare mutable properties and each accessor after grants and revocations. Inspect public and private constructors with direct and nested argument types from a binary dependency. Reading visibility must leave their annotation enums uninitialized. |
| revoked-defaults | Grant and revoke private access. Require denial before a second default expression or method body runs. Full checks the explicit call after revocation because of [F6](../../docs/library-bugs.md). |
| collection-views | Compare read-only and mutable type pairs for eight collection interfaces. Check equal JVM classifiers, distinct Kotlin types, nested nullability, type parameter identity and repeated return types. |
| callbacks | Dispatch a multi-arity function, a read-only list and JVM continuation through typed methods and a setter. Observe a side-effecting arity getter, reject a forged unary callback and require the logical owner of a static method. |
| ledger-totals | Check three-argument function dispatch, integer widening and a missing vararg. Require wrong owners, null static owners and invalid arguments to leave the ledger untouched. |
| ticket-sales | Check when typed constructors reject primitive, reference and nested value-class arguments relative to class initialization. Track entry with valid arguments, reject invalid moves and check JVM numeric widening. |
| job-binding | A listener implements both a fixed unary callback and FunctionN. Compare its public effects through a typed function handle and call. Both must dispatch once without consulting the variable arity. |
| foreign-defaults | Read private class literals from a plain library with no generated accessors. Use explicit overrides and a public default as controls, including nested array arguments. |
| nested-defaults | Repeat the same reads for a public nested JVM class inside a private Kotlin class. Both hidden defaults still need warnings even when the JVM can load the class directly. |
| jvm-factories | Construct separate Java builders, an atomic counter and Kotlin defaults. A nested class must run its own default without initializing its private owner. A private binary constructor competes only when all its arguments are optional. Check all seven fallback decisions with Full installed. |
| portable-factories | Check factory availability independently of execution for visibility, overloaded constructors, required arguments and varargs. Resolve a service by ancestry and compare delayed default evaluation on two creations with Full. |
| portable-choice | Alternate between two runtime annotation filters. Compare entry order, singleton and data flags, factory availability and evaluation count with Full. Every root has a marker, and the repeated root must appear only once. |
| portable-filter | Exclude JDK classes from literal subtype and annotation queries. Check the surviving classes against Full. Each unexpected lookup must repeat on two different roots between fixed SOURCE warnings. |
| portable-parents | Query the ancestors of LongAdder and DoubleAdder without reading internal JDK annotations. Require both catalog calls to report the same parent if name lookup becomes necessary. |
| portable-binary | Read SOURCE, BINARY and private annotations from a JVM producer without its compile-only dependency. Check saved and fused catalogs against Full and the producer declarations. Verify the [public lookup messages](../../docs/architecture.md#portable-jvm-catalogs) at both call sites. A lost private token reader must add a lookup at each use of Published while preserving both marker warnings and the two JDK lookups. |
| portable-views | Compare literal and saved queries against Full for transitive collection interfaces, JVM aliases, repeated roots and annotations. |
| portable-tags | Keep the producer annotations available to a separately compiled JVM reader. Check ordered SOURCE, BINARY and runtime tags and compare saved and literal queries with Full and the producer declarations. |
| replacement | Compile the consumer against an unindexed library. Replace its parent with the same JVM getter exposed as a Kotlin function. Compare inherited properties and functions with and without a plain marker interface. Run the generated path without Full or Lite. |
| derivations | Resolve inherited and declared slots on a transitive plain dependency, a binary marker, a local class and a platform interface. A transitive parent must need a warning with and without a direct marker interface. |
| origin-queries | Read property names and values from the same file, a neighboring source, a local subclass and a plain binary. Expect warnings only for the two queries that include dependency members. |
| compatibility | Resolve singletons, an internal named companion, all four Kotlin visibilities and ordered generic parents with a plain dependency and Full fallback. Verify warnings at each call and compare type tokens. |
| message-formats | Compare public array class literals on freshly compiled and binary owners. Verify each component name and dimension through nested annotations, including a primitive array beside a reference array. |
| columns | Read nested defaults and explicit arrays of private class literals from a second compilation in another package. Check dimensions, classifiers and each fallback warning. |
| facades | Read two Kotlin file facades through Lite, including a property and non-public functions. Compare public function discovery across both files against direct references. |
| suspend-results | Compare direct Kotlin calls with `callSuspend` and `callSuspendBy` for immediate and delayed completions, nulls, primitive and reference value classes, a generic bridge, inherited defaults and Unit. The direct oracle avoids [F16 and F17](../../docs/library-bugs.md). |
| handles | Read unique and ambiguous typed properties, widen a bound numeric argument, grant and revoke access to a private suspend method, and exercise both suspend entry points. An unmodified caller enumerates overloads and invokes the two explicitly named handlers next to the generated bridge and its accessor. |
| catalog | Fused and stored portable catalogs agree on duplicate roots, strict subtypes, annotations, nested names, singleton identity and eligible factories. |
| enums | Visibility, variance and parameter-kind enums retain ordinary Kotlin behavior and issue zero reflection warnings alongside a real reflection call. |
| foreign | A custom enum in a Lite subpackage still reports its unsupported method. |
| outer | An inner constructor, method and deferred lambda share the correct enclosing instance. Two getters reserve the initial name and the JVM signature of the first suffixed synthetic accessor. |
| outer-local | A default lambda reads a local object of the enclosing type. Its result must agree with a direct invocation. The indexed class lookup stays warning-free even though the dynamic callable may require fallback. |
| selectors | A custom predicate visits both candidates and a captured receiver preserves the missing-member exception. Count the fused lookup and its predicate exactly once in REPORT. |
| partitions | A frozen caller discovers both class names and invokes 97 functions from one file with classes, a property and functions. |
| related | Annotations, parents, nested types, a companion, properties and both constructor lookups resolve statically. Only dynamic invocation reports fallback. |
| related-indexed | The same class and calls with only `QUERY_SPECIALIZATION` disabled exercise the indexed fallback analysis. |
| omissions | Exercise all eight subsets of inherited defaults through an override. Compare dependent field values and their evaluation order. Supplied nulls, strings and opaque payloads are valid, distinct inputs. |
| bill-totals | Pass explicit null through an inherited suspend method with four dependent defaults. Compare a non-null value class with its nullable sibling by hash, preserve side effects and distinguish zero from null. |
| masks | Omit both ends of a 32-bit suspend mask. Include a context but exclude both receivers when counting bits. With 33 bits a method from an unindexed library still supports omission. |
| classes | A caller compiled once against a plain library lists strict descendants. The mutated compiler sees only class declarations. |
| arguments | The same binary caller reads parameter names from indexed top-level declarations. Reified functions stay out of the list. |
| literals | A class excluded from the index exposes its annotations, companion, nested classes and mutable property shape. |
| js | A Node.js consumer compares the size and selected class names of a portable subtype query against Kotlin type checks. Selecting Other instead of Child preserves the size. |
| portable | A local filter type with no stable class ID must not match an unrelated root. |
| lite-shadow | The official Class.kotlin getter resolves the anchor. A same-package CharSequence overload must keep its side effect and return null. |
| lite-owners | Convert classes with and without a companion through Lite. A user-defined companionObject getter in the same package must execute twice and return null both times. |
| lite-parents | Check data class flags and ordered supertypes, including explicit versus implicit `Any`. Bind by parameter metadata and compare an inherited default with a required override under Lite. |
| lite | The official Lite runtime and its Reflekt adapter agree on a literal and ordinary visibility enum calls. |
| serialization | Executing the serialization compiler first makes the generated writer and its parameter kinds observable. |
| hidden | Read an unindexed class in a second compilation. A private method requires fallback for the full list. A private nested class must leave a public factory of the same name directly selectable. |
| inherited | An external parent without a provider must preserve the property list and warn about a possible fallback. |
| diagnostics | Four unsupported functions use separators and Unicode. The opt-in decision keys must retain their canonical spelling. |

The [Java history](../compiler_profile_history.py) uses the same classes as the [Gradle seed](../mutation/README.md). Each K2 arm runs four compiler iterations in three processes. The initial compilation populates the lookup cache. Editing only `Ancestor.kt` recompiles it and invalidates a separate constant reader in `Canary.kt`. This guarantees a refresh even if the mutant loses both ancestor lookups. The clean compilation uses a fresh cache. Replay verifies the dirty sources, markers and REPORT for each iteration. Only the edited application's returned value can earn credit, with the original and clean results fixed.

At the 32-bit boundary the masks profile compares omissions with ordinary Kotlin calls and checks fully supplied calls against Full. With omitted arguments, kotlin-reflect 2.4.21 and 2.5.0 throw `KotlinReflectionInternalError`. To observe this separately, reuse the unmodified classes from a masks run. Set `out` to the audit directory and `inputs` to its classpath configuration.

```sh
version=2.5.0
full=$(python3 -c 'import json,sys; print(json.load(open(sys.argv[1]))[sys.argv[2]]["full"])' "$inputs" "$version")
java -Xverify:all -cp "$out/$version/masks/oracle/classes:$out/$version/MaskLibrary-external:$full" boundary.MasksKt full-defaults
```

The lite and serialization profiles also require these optional fixture inputs.

```sh
./gradlew :reflekt-lite:publishAllPublicationsToFixtureRepository
./gradlew --configuration-cache -p integration/compiler_mutation mutationAdapters
```

The portable readers with compile-only markers need JDK 17. In `portable-binary` both REPORT messages about `jdk.internal.ValueBased` must disappear to confirm loss. In `portable-filter` an unexpected lookup must name each excluded root of the affected query kind at its exact call site. In `portable-parents` a new lookup must identify the same ancestor for both adders. All three require two SOURCE warnings, K2's independent version INFO and verified flags in `processes.json`.

The js profile requires Node.js and the two matching Kotlin/JS standard libraries. It compiles a fresh KLIB, links without the plugin, then runs the program under Node.js. The uninstrumented confirmation must reproduce both the KLIB contents and generated JavaScript. Report this result separately from JVM application outcomes.

```sh
./gradlew --configuration-cache -p integration/compiler_mutation mutationJsInputs
python3 integration/compiler_audit.py --jar "$jar" --out build/check-js js=cd01f4185a6b0bbb6ea84c82
```

The ordinary Full, Lite or direct-language invocation, unchanged Reflekt plugin and instrumented coverage run must agree with the explicit fixture contract. The [partial profiles](../compiler_profile_inputs.py) install the production fallback. A changed response needs an exact marker hit in each planned phase, an independent marker-free compile and run with matching class hashes, plus a restored control. Every invocation uses fresh processes. The hidden profile reuses a class output directory within one trial. It does not simulate Gradle task selection or caching.

Read `audit.json` for the inventory digest and source identities, the per-target receipts for evidence and `outcomes.json` for both versions. Value and public diagnostic differences are reported separately. The JVM summary, decision trace and named warnings must agree for each compiler step. An internal trace alone earns no credit. A compile error, timeout, JVM failure, unvisited site, unstable response or unchanged value does not confirm a difference. The command succeeds only if both versions confirm the requested comparisons.

## Compare optimization and diagnostic modes

For a JVM profile with checked source positions and signatures, run the same consumer with all optional passes enabled and disabled. This replaces any profile-specific pass exclusions. Each REPORT execution must match the reference and the source contract. STRICT must reject exactly the reported locations, operations and reasons. A warning-free stage must emit identical classes in both modes. A binary reader uses its own mode's producer. A rejection never earns mutation credit.

For `lite`, `lite-owners`, `lite-parents` and `facades`, prepare `mutationAdapters` as above. Only the transformed programs load the Reflekt bridge. Use `--adapters` to select a different adapter manifest.

```sh
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/check-modes intersections
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/check-facades facades
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/check-tags portable-tags
python3 integration/compiler_oracle_modes.py --jar "$jar" --out build/check-order route-order \
    --runtime-java "$JAVA_HOME/bin/java" --runtime-java "$JDK21/bin/java"
```

Set `JDK21` to a second JDK for the last example. Each `--runtime-java` replays every successful JVM control from class directories and from JARs, preserving caller, services and classpath order. It compares each application with that K2 and mode's raw value. A mismatch, malformed log, timeout or failed launch makes the check fail. Inspect `runtimes.json` and the per-run logs. This optional check skips recompilation, excludes incremental edit histories and carries no mutation credit.

Portable profiles skip the JVM pass matrix. Both policies must compile complete catalogs silently and emit identical classes. For the three readers with compile-only markers, the producers must match. STRICT must reject the reader with exactly the unresolved marker errors and name lookups at the REPORT sites. These rejections never earn credit.

## Reachability map

Run the controls alone to plan which profile can exercise each instruction. `suite` adds the paired campaign’s application. Any subset of profile names is valid. Omit `js`, `lite`, `lite-shadow`, `lite-owners`, `facades` and `serialization` to avoid their optional inputs.

```sh
python3 integration/compiler_audit.py --jar "$jar" --out build/check-map --map-only \
    suite classes arguments literals hidden inherited diagnostics portable lite lite-shadow serialization js \
    enums foreign outer outer-local selectors partitions related related-indexed masks
```

`observability.tsv` keeps every applicable body instruction and the profiles reaching it on each K2 version. A paired candidate requires a shared profile. Empty rows and sites reached only through different profiles remain visible. `observability.json` counts target executions before and after routing on coverage. It excludes control runs and confirmation retries.

A targeted run also writes a map for its selected profiles. Reaching an instruction does not prove a behavior change. Compare outcomes for the same ID across both versions, retain failed trials, then repeat changed behavior without instrumentation. These audits never rewrite an earlier result, contribute points to the campaign or remove a site from its denominator.
