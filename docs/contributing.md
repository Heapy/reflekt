# Verifying changes

Run the [build and consumer matrix](../README.md#build-and-verify) before submitting changes.

* Put small compiler regressions under `compiler/src/commonTest/data/box`. Each file defines a `box()` returning `"OK"`. DevKit generates tests for each compiler.
* Test metadata and invocation without a compiler plugin in `core/src/test`. Check the standard adapter in `runtime/src/test` and discovery in `dsl/src/test`.
* Exercise packaging, classpath boundaries, bytecode and incremental changes in `integration/check.sh`. The script copies the fixture under `build/consumer-<version>` before editing sources. Add literal calls to `FastPath.kt` and dynamic operations to `Dynamic.kt`. Both run without the reflection JAR.
* Keep the documentation under `docs/` runnable as static files. Run `./gradlew site` to assemble the versioned guide and Dokka API under `build/site`. The Documentation workflow deploys this directory to GitHub Pages.

For compiler API differences, split the DevKit version hierarchy and keep the shared IR transformation independent of version checks.

## Checking performance budgets

Use the `Architecture performance budgets` workflow. It checks out the pre-migration revision and the candidate on the same runner. The standard profile measures the same API and 32-receiver workloads, then runs eleven matched clean and incremental build trials on 500 classes. The comparison reports uncertainty for time and allocation budgets. Smoke and quick profiles only verify the pipeline.

Local runs use a fresh consumer directory. Keep the fixture repository unchanged throughout the run. The report records dirty state and published JAR hashes, and the exporter rejects local modifications. Run `python3 -m unittest discover -s integration` to test the measurement code without Gradle.

## Extending the measurements

Run `Extended JVM measurements` with `matrix` for all JMH workloads or `large` for 1,000 and 10,000 single-class files. The standard runs keep all engines of a workload on the same host. For a local correctness check after publishing the fixtures, run `python3 integration/benchmark_matrix.py --profile smoke`.

* `calls` measures zero to ten explicit arguments, reading a generic type parameter and resuming a suspended method on the caller thread. Only Full and the standard Reflekt adapter expose annotation lookup.
* `receivers` shares prevalidated handles across 1, 4 and 16 workers. Each worker rotates through 1, 32, 256 or 1,024 classes with its own cursor. The direct call is the control. Times are per worker.
* `discovery` returns the 1,024 annotated classes and implementations from the Reflekt catalog. Full and Lite have no matching classpath search.
* `large` compares Full, a full index and one indexed class. Every edit must recompile just the changed file and produce the new result. The in-process compiler heap is 8 GiB for each configuration.

## Updating the JVM comparison

Run the `JVM performance` workflow with the `standard` profile and `comparison` suite. This measures all workloads sequentially on one host. The exporter checks the commit, JVM, CPU, fork count, iteration count and units before replacing the snapshot.

```sh
python3 integration/export_benchmarks.py --run "$RUN_ID"
./gradlew site
```

Check `build/site/performance.html` and `build/site/measurements.json` before committing the snapshot.
