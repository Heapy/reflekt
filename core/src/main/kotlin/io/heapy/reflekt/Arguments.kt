package io.heapy.reflekt

// Match KCallable.call directly, including the trailing continuation of a suspend call.
public typealias Arguments = Array<out Any?>

internal object Missing
fun isArgumentOmitted(args: Arguments, index: Int) = args[index] === Missing
