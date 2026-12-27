package io.heapy.reflekt

import java.security.MessageDigest

internal const val CONSTRUCTOR_ABI_PACKAGE = "io.heapy.reflekt.generated.constructors"

internal fun constructorAbiClass(internalName: String): String =
    "C" + MessageDigest.getInstance("SHA-256").digest(internalName.toByteArray()).take(16).joinToString("") { "%02x".format(it) }
