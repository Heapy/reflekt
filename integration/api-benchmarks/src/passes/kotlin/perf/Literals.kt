package perf

import kotlin.reflect.full.memberProperties

class LiteralSample(val number: Int)

internal fun literalFlag() = LiteralSample::class.isFinal

internal fun literalProperty(index: Int) = LiteralSample::class.memberProperties.elementAt(index).name
