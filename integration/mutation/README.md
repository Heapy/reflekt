# Mutation pilot

Run on JDK 17 from the repository root.

    python3 -m unittest discover -s integration -p test_mutation.py
    python3 integration/mutation.py

Use `--suite pit` or `--suite seeded` for a single suite. Add `--offline` after Gradle has cached the tools and both Kotlin plugins. Each run replaces `build/reports/mutation/<suite>`. Keep the entire folder as a CI artifact.

To split nightly work across isolated runners, run PIT separately and run each of these groups once. Each group rebuilds its own unmodified controls. Reports land in `build/reports/mutation/seeded-<group>`.

    python3 integration/mutation.py --suite seeded --group core
    python3 integration/mutation.py --suite seeded --group compiler
    python3 integration/mutation.py --suite seeded --group optimizations

## What counts

The PIT run mutates JVM production classes compiled into core, including shared sources, with the default mutators. Only core JUnit tests run against these mutants. Code exercised solely by compiler fixtures can appear uncovered here. The optional Gradle task loads PIT and its JUnit bridge in a dedicated tool configuration.

The reporter reconciles the XML with PIT's final mutation count. Only a `KILLED` row with a test witness scores. PIT also counts timed-out mutants as detected in its console output. Timeouts, survivors and uncovered mutants all remain in the denominator here. Execution errors fail the run.

The seeded suite builds unmodified controls before each campaign. Every mutant gets a fresh Gradle project, Kotlin state and test output with the build cache disabled. Only controls publish to a temporary file repository. Compiler trials swap the DevKit JAR, verify its selection and run the resulting application without `kotlin-reflect`.

Two edits exercise Gradle's active lookup tracker. `omit-lookup` adds a getter without changing the constructor. `omit-ancestor` renames a Kotlin method behind an unchanged Java superclass. Its control must recompile both the literal query and the indexed leaf through their SAM lookups on the Kotlin ancestor. A kill requires the exact stale result from a real incremental build and a correct clean rebuild with the same mutant. Each `*-incremental.txt` records the affected sources and reasons.

The compiler group checks recognition of a class modifier, attribution of unsupported Java calls in REPORT, constructor argument order, receiver evaluation count and incremental lookups. The REPORT witness reconciles both Java signatures, locations, risk flags and reasons with the trace and aggregate counts before checking the invoked method name.

The optimization group introduces one fault per optional pass. It checks literal modality, case-sensitive lookup, direct instance checks, nested class queries, compact metadata and shared JVM signatures. Each observed failure must disappear after a clean build with just the affected pass disabled.

A runtime seed requires an assertion in its exact named JUnit test. A compiler seed requires its exact wrong result on both K2 versions. Compilation failures, unrelated exceptions and tool failures cannot kill seeds. Any seed left alive fails the run.

## Reading the evidence

* `summary.md` and `summary.json` give counts per scope. The PIT subgroups overlap the core total. Resolution includes both resolution and selection. Each compiler defect counts once across versions. The selected compiler defects test specific behaviors. A separate [full compiler campaign](../compiler_mutation/README.md) checks the 40% minimum and tracks the 85% goal.
* `mutants.json` records each source path, line, status and test. For inline Kotlin, `bytecode_line` retains PIT's JVM line and `line` points to the enclosing KotlinDebug call site. `mutations.xml` and `pit.log` retain the original evidence.
* `unresolved.tsv` lists every row without kill credit. Reproduce a seeded failure from its directory of Gradle logs and JUnit XML or JVM output. The exact edit, per-version outcomes, expected and altered compiler observations and optional pass name are in `mutants.json`.
* To exclude a reviewed PIT survivor, append an object with `id` and `reason` to `equivalent.json`. Explain why no observable behavior can change. IDs include the source file digest. Missing reasons, stale IDs, duplicates and decisions for uncovered mutants fail validation.

Each PIT scope must meet the [quality plan](../../docs/quality-and-reliability.md#3-mutation-testing) on unrounded counts. A missing scope, no applicable mutants or an execution error fails verification. The report retains individual verdicts and unresolved rows for diagnosis. Every seeded defect must reach its named witness.

## Calibration on b371dd43

On JDK 17, PIT 1.31.1 and the 1.2.3 JUnit bridge generated the same 1,630 production mutants before and after the first 13 core matrix tests. No equivalent mutants were excluded. The initial reference run used 84 core tests.

| Scope | Killed before | Killed with 97 tests | Survived | Uncovered | Timed out |
|---|---:|---:|---:|---:|---:|
| Core | 667 | 832 | 325 | 451 | 22 |
| Types | 139 | 144 | 60 | 60 | 0 |
| Argument binder | 68 | 112 | 17 | 3 | 0 |
| Resolution | 82 | 143 | 46 | 74 | 1 |

The survival, coverage and timeout counts refer to the 97-test run. The new witnesses caught 73 previous survivors and 92 previously uncovered mutants. These counts describe the calibration snapshot. Regenerate the report when sources, tests or tool versions change.
