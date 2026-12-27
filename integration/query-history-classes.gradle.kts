// Append to the clean Reflekt build. Leave the IC outputs and their classpath untouched.
val incremental = project(":history").layout.buildDirectory.dir("classes/kotlin/main")
val cleanOutput = layout.buildDirectory.dir("classes/kotlin/main")
tasks.register("compareClasses") {
    dependsOn("classes")
    doLast {
        fun classes(root: File) = root.walk().filter { it.extension == "class" }.associateBy { it.relativeTo(root) }

        // K2 emits one source location at the start of the default expression in a clean compile.
        // Loading the annotation from a class file loses just that location. Keep every other debug record.
        fun replay(bytes: ByteArray, parameter: String, omitLine: Int? = null): ByteArray {
            var omitted = false
            val writer = ClassWriter(0)
            ClassReader(bytes).accept(object : ClassVisitor(Opcodes.ASM9, writer) {
                override fun visitMethod(
                    access: Int, name: String, descriptor: String, signature: String?, exceptions: Array<out String>?
                ): MethodVisitor {
                    val method = super.visitMethod(access, name, descriptor, signature, exceptions)
                    if (name != "<init>" || access and Opcodes.ACC_SYNTHETIC == 0 ||
                        descriptor != "(${parameter}ILkotlin/jvm/internal/DefaultConstructorMarker;)V"
                    ) return method
                    return object : MethodVisitor(Opcodes.ASM9, method) {
                        override fun visitLineNumber(line: Int, start: Label) {
                            if (!omitted && line == omitLine && start.offset == 6) omitted = true
                            else super.visitLineNumber(line, start)
                        }
                    }
                }
            }, 0)
            check(omitLine == null || omitted) { "Missing clean annotation default line $omitLine at offset 6" }
            return writer.toByteArray()
        }

        val ic = classes(incremental.get().asFile)
        val clean = classes(cleanOutput.get().asFile)
        check(ic.isNotEmpty() && ic.keys == clean.keys) {
            "Different classes. Only IC ${ic.keys - clean.keys}, only clean ${clean.keys - ic.keys}"
        }
        for ((path, file) in ic) {
            val left = file.readBytes()
            val right = clean.getValue(path).readBytes()
            if (left.contentEquals(right)) continue
            val parameter = when {
                path.name.endsWith("\$annotationImpl\$api_Label\$0.class") -> "Ljava/lang/String;"
                path.invariantSeparatorsPath == "query/DefaultsKt\$annotationImpl\$api_Layer\$0.class" -> "[Lapi/Label;"
                else -> error("Different IC and clean class files for $path")
            }
            val defaultLine = if (path.parent == "api") 4 else 3
            check(replay(left, parameter).contentEquals(replay(right, parameter, defaultLine))) {
                "Different IC and clean class files for $path"
            }
        }
    }
}
