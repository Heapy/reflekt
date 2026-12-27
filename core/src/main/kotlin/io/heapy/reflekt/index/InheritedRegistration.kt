package io.heapy.reflekt.index

import io.heapy.reflekt.invocation.ProtectedEnumMethod
import io.heapy.reflekt.metadata.MetadataBuilder
import io.heapy.reflekt.metadata.inherited
import kotlin.reflect.KClass
import kotlin.reflect.KType

public fun registerInherited(sink: MetadataBuilder, name: String, signature: KType, flags: Int) {
    if (name != "clone" && name != "finalize") return sink.inherited(name, signature, flags)
    val owner = (signature.arguments.first().type!!.classifier as KClass<*>).java
    val fn = ProtectedEnumMethod(owner, name)
    sink.add(fn, signature, flags, emptyList()) { fn.invokeOpened(it[0]!!, fallback) }
}
