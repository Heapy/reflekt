package external

// Reflection does not promise declaration order. Use the VM's own annotation method order.
fun Class<out Annotation>.defaultOrder(): List<String> = declaredMethods.map { it.name }.filterNot { it == "requested" }
