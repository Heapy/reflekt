"""Workload for each optional pass, checked against the compiled enum by checkArchitecture."""
LOOKUP = ("ApiCalls.findAndConstruct", "ApiCalls.findAndInvoke")
GENERATED = ("ApiCalls.construct", "ApiCalls.invoke", "ApiCalls.read", "ApiCalls.invokeDefault")
PASSES = {
    "CONSTANT_FOLDING": ("Passes.literalFlag",),
    "MEMBER_LOOKUP_FUSION": LOOKUP,
    "DIRECT_INVOCATION": LOOKUP,
    "QUERY_SPECIALIZATION": ("Passes.literalProperty",),
    "COMPACT_METADATA": GENERATED,
    "SHARED_REFERENCES": GENERATED,
}


def variants() -> dict[str, list[str]]:
    names = list(PASSES)
    return {"enabled": names, "disabled": [],
            **{f"without_{omit}": [n for n in names if n != omit] for omit in names}}
