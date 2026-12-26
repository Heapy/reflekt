package perf

import kotlin.reflect.full.memberProperties

internal fun literalFlag() = Sample::class.isFinal

internal fun literalProperty(index: Int) = Sample::class.memberProperties.elementAt(index).name
