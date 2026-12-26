package org.jetbrains.reflekt

/** Stable bit assignments shared by the compiler's index writer and the JVM reader. */
internal object Modifiers {
    const val DATA = 1
    const val INNER = 2
    const val VALUE = 4
    const val COMPANION = 8
    const val OPEN = 16
    const val FINAL = 32
    const val SEALED = 64
    const val ABSTRACT = 128
    const val FUN = 256
}
