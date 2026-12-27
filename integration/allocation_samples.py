"""Validate per-thread samples at collection and again when replaying an audit."""
from benchmark import JAVA, PROFILES

# Operations per batch, excluded warm-up batches, recorded batches per fork.
BATCHES = {"standard": (262144, 8, 6), "quick": (65536, 4, 4), "smoke": (4096, 2, 2)}


def parse_batches(text, batches):
    controls, zero, positive, count, *samples = map(int, text.split())
    return validate_batch(controls, zero, positive, count, samples, batches)


def validate_batch(controls, zero, positive, count, samples, batches):
    if not all(type(v) is int for v in (controls, zero, positive, count, *samples)):
        raise ValueError("Malformed allocation counter")
    if controls != 4096:
        raise ValueError(f"Expected control count from AllocationProbe (4096), got {controls}")
    if zero != 0:
        raise ValueError(f"Expected zero allocation in the primitive store control, got {zero}")
    if positive < controls * 64:
        raise ValueError("Invalid positive allocation control")
    if count <= 0 or len(samples) != batches or any(value < 0 for value in samples):
        raise ValueError("Received incomplete thread allocation batches")
    return dict(controlCount=controls, zeroBytes=zero, positiveBytes=positive, operations=count, bytes=samples)


def read_allocations(record, revisions, profile):
    """Match every probe to the original JMH run and recompute statistics from the raw counters."""
    expected = dict(profile=profile, jvmArgs=JAVA[1:], settings=list(BATCHES[profile]))
    keys = set(revisions["before"]["allocationInputs"])
    for side, run in revisions.items():
        if set(run["allocationInputs"]) != keys or record["revisions"][side] != run["identity"]:
            raise ValueError(f"Different allocation inputs for {side}")
        for field, value in dict(expected, java=run["java"], platform=run["platform"]).items():
            if record.get(field) != value:
                raise ValueError(f"Allocation profile mismatch for {field}")
    count, _, batches = BATCHES[profile]
    pairs = {}
    for pair in record["results"]:
        suite, engine, name = key = pair["suite"], pair["engine"], pair["operation"]
        if key not in keys or key in pairs:
            raise ValueError(f"Unexpected allocation trial {key}")
        for side, run in revisions.items():
            jars, gc = run["allocationInputs"][key]
            if jars is not None:
                probe = record["classpaths"][suite][engine][side]
                # The probe app contains the extra driver class. All dependencies must match byte for byte.
                if probe[1:] != jars[1:] or probe[0]["name"] != jars[0]["name"]:
                    raise ValueError(f"Different allocation classpath for {side} {key}")
            samples = pair["forks"][side]
            if gc != pair["gc"][side] or len(samples) != PROFILES[profile][0]:
                raise ValueError(f"Different or incomplete allocation evidence for {side} {key}")
            for trial in samples:
                validate_batch(trial["controlCount"], trial["zeroBytes"], trial["positiveBytes"],
                               trial["operations"], trial["bytes"], batches)
                if trial["operations"] != count:
                    raise ValueError(f"Wrong trial size for {side} {key}")
        pairs[key] = pair["forks"]
    if pairs.keys() != keys:
        raise ValueError("Missing thread allocation trials")
    return pairs
