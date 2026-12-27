package io.heapy.reflekt.contract

/** Increment when an existing provider would call incompatible registration or invocation code. */
internal object IndexFormat {
    const val VERSION = 15
    const val METADATA = "io.heapy.reflekt.ReflektIndexMetadata"
    const val METHOD = "formatVersion"

    fun mismatch(owner: String, actual: Int?): String =
        "Reflekt index format mismatch in $owner. Expected $VERSION, found ${actual ?: "unversioned"}. " +
            "Align the compiler plugin and runtime, then rebuild all indexed modules."
}
