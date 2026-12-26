# Verifying changes

Run the [build and consumer matrix](../README.md#build-and-verify) before submitting changes.

* Put small compiler regressions under `compiler/src/commonTest/data/box`. Each file defines a `box()` returning `"OK"`. DevKit generates tests for each compiler.
* Verify standard reflection semantics, nullability and dynamic invocation in `runtime/src/test`.
* Exercise packaging, classpath boundaries, bytecode and incremental changes in `integration/check.sh`. The script copies the fixture under `build/consumer-<version>` before editing sources. Add literal calls to `FastPath.kt` and dynamic operations to `Dynamic.kt`. Both run without the reflection JAR.
* Keep the documentation under `docs/` runnable as static files. GitHub Pages serves this directory from `master`.

For compiler API differences, split the DevKit version hierarchy and keep the shared IR transformation independent of version checks.
