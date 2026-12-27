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
| enums | Visibility, variance and parameter-kind enums retain ordinary Kotlin behavior and issue zero reflection warnings alongside a real reflection call. |
| foreign | A custom enum in a Lite subpackage still reports its unsupported method. |
| outer | An inner constructor, method and deferred lambda share the correct enclosing instance. A colliding JVM getter tests synthetic accessor naming. |
| outer-local | A default lambda reads a local object of the enclosing type. Its result must agree with a direct invocation on the same receiver. |
| selectors | A custom predicate visits both candidates and a predicate capturing a different receiver preserves the missing-member exception. |
| partitions | A frozen caller discovers both class names and invokes 97 functions from one file with classes, a property and functions. |
| related | Annotations, parents, nested types, a companion, properties and both constructor lookups resolve statically. Only dynamic invocation reports fallback. |
| related-indexed | The same class and calls with only `QUERY_SPECIALIZATION` disabled exercise the indexed fallback analysis. |
| masks | An inherited suspend method handles defaults at both ends of a 32-argument mask and a dependent default after an explicit override. |
| classes | A caller compiled once against a plain library lists strict descendants. The mutated compiler sees only class declarations. |
| arguments | The same binary caller reads parameter names from indexed top-level declarations. Reified functions stay out of the list. |
| literals | A class excluded from the index exposes its annotations, companion, nested classes and mutable property shape. |
| js | A Node.js consumer compares a generated portable subtype query with a Kotlin language check. |
| portable | A local filter type with no stable class ID must not match an unrelated root. |
| lite | The official Lite runtime and its Reflekt adapter agree on a literal and ordinary visibility enum calls. |
| serialization | Executing the serialization compiler first makes the generated writer and its parameter kinds observable. |
| hidden | A second compiler invocation reads an unindexed class from the output directory. Hidden names affect member lists and fallback warnings. |
| inherited | An external parent without a provider must preserve the property list and warn about a possible fallback. |
| diagnostics | Four unsupported functions use separators and Unicode. The opt-in decision keys must retain their canonical spelling. |

The masks profile compares both omissions to ordinary Kotlin calls and checks an explicit 32-argument call against Full. With omitted arguments, kotlin-reflect 2.4.21 and 2.5.0 throw `KotlinReflectionInternalError`. To observe this separately, reuse the unmodified classes from a masks run. Set `out` to the audit directory and `inputs` to its classpath configuration.

```sh
version=2.5.0
full=$(python3 -c 'import json,sys; print(json.load(open(sys.argv[1]))[sys.argv[2]]["full"])' "$inputs" "$version")
java -Xverify:all -cp "$out/$version/masks/oracle/classes:$full" boundary.MasksKt full-defaults
```

The lite and serialization profiles also require these optional fixture inputs.

```sh
./gradlew :reflekt-lite:publishAllPublicationsToFixtureRepository
./gradlew --configuration-cache -p integration/compiler_mutation mutationAdapters
```

The js profile requires Node.js and the two matching Kotlin/JS standard libraries. It compiles a fresh KLIB, links without the plugin, then runs the program under Node.js. The uninstrumented confirmation must reproduce both the KLIB contents and generated JavaScript. Report this result separately from JVM application outcomes.

```sh
./gradlew --configuration-cache -p integration/compiler_mutation mutationJsInputs
python3 integration/compiler_audit.py --jar "$jar" --out build/check-js js=cd01f4185a6b0bbb6ea84c82
```

The ordinary Full, Lite or direct-language invocation, unchanged Reflekt plugin and instrumented coverage run must agree with the explicit fixture contract. Only hidden and inherited use Full fallback in an indexed deployment. A changed response needs an exact marker hit in each planned phase, an independent marker-free compile and run with matching class hashes, plus a restored control. Every invocation uses fresh processes. The hidden profile reuses a class output directory within one trial. It does not simulate Gradle task selection or caching.

Read `audit.json` for the inventory digest and source identities, the per-target receipts for evidence and `outcomes.json` for both versions. Value and public diagnostic differences are reported separately. An absent opt-in trace requires a complete summary and all four source diagnostics. A compile error, timeout, JVM failure, unvisited site, unstable response or unchanged value does not confirm a difference. The command succeeds only if both versions confirm the requested comparisons.

## Reachability map

Run the controls alone to plan which profile can exercise each instruction. `suite` adds the paired campaign’s application. Any subset of profile names is valid. Omit `js`, `lite` and `serialization` to avoid their optional inputs.

```sh
python3 integration/compiler_audit.py --jar "$jar" --out build/check-map --map-only \
    suite classes arguments literals hidden inherited diagnostics portable lite serialization js \
    enums foreign outer outer-local selectors partitions related related-indexed masks
```

`observability.tsv` keeps every applicable body instruction and the profiles reaching it on each K2 version. A paired candidate requires a shared profile. Empty rows and sites reached only through different profiles remain visible. `observability.json` counts target executions before and after routing on coverage. It excludes control runs and confirmation retries.

A targeted run also writes a map for its selected profiles. Reaching an instruction does not prove a behavior change. Compare outcomes for the same ID across both versions, retain failed trials, then repeat changed behavior without instrumentation. These audits never rewrite an earlier result, contribute points to the campaign or remove a site from its denominator.
