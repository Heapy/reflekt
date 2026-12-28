package cases

import kotlin.reflect.KCallable

/** Java has no Kotlin compiler pass to resolve the handle at KCallable.call. */
internal fun forJava(member: KCallable<*>): KCallable<*> = io.heapy.reflekt.resolution.indexedCallable(member)
