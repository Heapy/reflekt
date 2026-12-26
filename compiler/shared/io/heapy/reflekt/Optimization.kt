package io.heapy.reflekt

/** Independent optional transformations. Disabling them keeps recognition and validation enabled. */
public enum class Optimization {
    CONSTANT_FOLDING,
    MEMBER_LOOKUP_FUSION,
    DIRECT_INVOCATION,
    QUERY_SPECIALIZATION,
    COMPACT_METADATA,
    SHARED_REFERENCES,
}
