# Verifying changes

Run the [build and consumer matrix](../README.md#build-and-verify) before submitting changes.

* Put small compiler regressions under `compiler/src/commonTest/data/box`. Each file defines a `box()` returning `"OK"`. DevKit generates tests for each compiler.
* Verify standard reflection semantics, nullability and dynamic invocation in `runtime/src/test`.
* Exercise packaging, classpath boundaries, bytecode and incremental changes in `integration/check.sh`. The script copies the fixture under `build/consumer-<version>` before editing sources. Add literal calls to `FastPath.kt` and dynamic operations to `Dynamic.kt`. Both run without the reflection JAR.
* Keep the documentation under `docs/` runnable as static files. Run `./gradlew site` to assemble the versioned guide and Dokka API under `build/site`. The Documentation workflow deploys this directory to GitHub Pages.

For compiler API differences, split the DevKit version hierarchy and keep the shared IR transformation independent of version checks.

## Updating the JVM comparison

Run the `JVM performance` workflow with the `standard` profile for `all`, `dispatch` and `scale`. Use the IDs of successful runs that tested the same compiler and runtime. The exporter checks the commit, fork count, iteration count and units before replacing the snapshot.

```sh
python3 integration/export_benchmarks.py --api "$ALL_RUN" --dispatch "$DISPATCH_RUN" --scale "$SCALE_RUN"
./gradlew site
```

Check `build/site/performance.html` and `build/site/measurements.json` before committing the snapshot.
