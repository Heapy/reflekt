package io.heapy.reflekt.index

import io.heapy.reflekt.platform.PlatformFallback
import kotlin.jvm.internal.ClassBasedDeclarationContainer
import kotlin.reflect.KClassifier

public fun fallback(type: KClassifier): PlatformFallback =
    (type as? ClassBasedDeclarationContainer)?.let { Registry.of(it.jClass).fallback } ?: fallback

public val fallback: PlatformFallback
    get() = Registry.context().fallback ?: throw UnsupportedOperationException(
        "No Reflekt metadata for this operation. Index the declaration or enable reflekt { fallback.set(true) }.",
    )
