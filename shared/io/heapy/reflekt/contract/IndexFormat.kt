package io.heapy.reflekt.contract

/** Increment when an existing provider would call incompatible registration or invocation code. */
internal object IndexFormat {
    const val VERSION = 26
    const val NAMESPACE = "io.heapy.reflekt.index"
    const val PRODUCER = "$NAMESPACE.ReflektIndex"
    const val DIRECTORY = "$NAMESPACE.ReflektDirectory"
    const val METADATA = "$NAMESPACE.ReflektIndexMetadata"
    const val SERVICE = "META-INF/services/$PRODUCER"
    const val LEGACY_SERVICE = "META-INF/services/io.heapy.reflekt.ReflektIndex"
    const val METHOD = "formatVersion"

    fun legacy(owner: String) = IllegalArgumentException(mismatch("$owner ($LEGACY_SERVICE)", null))

    fun mismatch(owner: String, actual: Int?): String =
        "Reflekt index format mismatch in $owner. Expected $VERSION, found ${actual ?: "unversioned"}. " +
            "Align the compiler plugin and runtime, then rebuild all indexed modules."
}
