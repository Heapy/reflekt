// Append to the clean Reflekt build. Leave the IC outputs and their classpath untouched.
val incremental = project(":history").layout.buildDirectory.dir("classes/kotlin/main")
val cleanOutput = layout.buildDirectory.dir("classes/kotlin/main")
tasks.register("compareClasses") {
    dependsOn("classes")
    doLast {
        fun classes(root: File) = root.walk().filter { it.extension == "class" }.associateBy { it.relativeTo(root) }

        val ic = classes(incremental.get().asFile)
        val clean = classes(cleanOutput.get().asFile)
        check(ic.isNotEmpty() && ic.keys == clean.keys) {
            "Different classes. Only IC ${ic.keys - clean.keys}, only clean ${clean.keys - ic.keys}"
        }
        for ((path, file) in ic) {
            check(file.readBytes().contentEquals(clean.getValue(path).readBytes())) {
                "Different IC and clean class files for $path"
            }
        }
    }
}
