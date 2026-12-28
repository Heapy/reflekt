# Replicate compiler witnesses

Use the merged output from a [full sharded campaign](../compiler_mutation/README.md#isolated-workers) and the checkout matching its plan. Keep the original artifacts read-only. Pin the **plan** hash saved in the dispatcher's trusted `manifest.json`. The worker bundle ID hashes the whole manifest.

```sh
source_dir=build/census
plan_id=$(python3 -c 'import json,sys; print(json.load(open(sys.argv[1]))["plan"])' "$bundle/manifest.json")
python3 integration/compiler_corroboration.py --source "$source_dir" --plan-id "$plan_id" \
    --out build/inspection.json
```

The inspector replays all shards and requires identical control, result and score records. It compares isolated exceptions against explicit source expectations for the epoch, value, receiver reads and rejected input on both K2 versions. `recorded` separates witnesses with collateral changes in the full program. `investigations` labels failures by ID for follow-up. A single shared application pair is a candidate for another experiment. `survivors` distinguishes changes to class files, internal decisions and public messages at specific locations. Only matching changes in both versions enter `changed_diagnostics`. `targets` groups survivors and unvisited sites by JVM method and descriptor.

The eight fixed probes in `integration/compiler_replica.py` refer to the ABI 29 inventory. To use a different compiler revision, first inspect the instructions and define new expectations for any changed IDs or fixture outputs. Supply the original compiler JAR plus a local `inputs.json` containing the exact artifacts used by the dispatcher. From the Gradle preparation directory these paths are available through the fixture build.

```sh
inputs=integration/compiler_mutation/build/inputs.json
python3 integration/compiler_replica.py --source "$source_dir" --plan-id "$plan_id" \
    --jar "$bundle/compiler.jar" --inputs "$inputs" --out build/replica
python3 integration/compiler_corroboration.py --source "$source_dir" --plan-id "$plan_id" \
    --jar "$bundle/compiler.jar" --inputs "$inputs" --replica build/replica --out build/confirmation.json
```

The replica may run on another host. It preserves the compiler, sources, classpaths, inventory and timeouts. Its host identity is recorded separately. It rebuilds Full and Reflekt controls, compiles each selected mutation twice without instrumentation and then rebuilds both unmutated Reflekt targets. The checker regenerates the mutated class hashes. It compares complete compiler messages, application outputs and generated class hashes against the archived trial. For successful builds, it also compares a single selected operation and its rejected receiver in fresh JVMs. Additional changes or an unexplained exception fail verification.

The linkage failure is a negative control. The rejected source cases require the exact messages, locations, severity and process status. An unrelated crash cannot satisfy the contract. All original outcomes, including compiler errors, remain in their original categories. Neither report contributes points to the strict score.
