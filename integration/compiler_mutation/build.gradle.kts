import groovy.json.JsonOutput

repositories {
    maven { url = uri("../../build/repo") }
    mavenCentral()
}

val versions = listOf("2.4.21", "2.5.0")
fun jars(vararg modules: String) = configurations.detachedConfiguration(
    *modules.map(dependencies::create).toTypedArray()
)

val paths = versions.associateWith { v ->
    val stdlib = "org.jetbrains.kotlin:kotlin-stdlib:$v@jar"
    mapOf(
        "compiler" to jars("org.jetbrains.kotlin:kotlin-compiler-embeddable:$v"),
        "full" to jars(stdlib, "org.jetbrains.kotlin:kotlin-reflect:$v@jar"),
        "dsl" to jars("io.heapy.reflekt:reflekt-dsl:2.0.0-SNAPSHOT@jar"),
        "runtime" to jars(stdlib, "io.heapy.reflekt:reflekt-runtime:2.0.0-SNAPSHOT@jar",
            "io.heapy.reflekt:reflekt-core:2.0.0-SNAPSHOT@jar"),
    )
}

val adapters = versions.associateWith { v ->
    mapOf(
        "lite" to jars("org.jetbrains.kotlinx:kotlinx.reflect.lite:1.2.0-RC",
            "org.jetbrains.kotlin:kotlin-metadata-jvm:$v").apply { isTransitive = false },
        "bridge" to jars("io.heapy.reflekt:reflekt-lite:2.0.0-SNAPSHOT@jar"),
        "serde" to jars("org.jetbrains.kotlinx:kotlinx-serialization-core-jvm:1.11.0").apply { isTransitive = false },
        "encoder" to jars("org.jetbrains.kotlin:kotlin-serialization-compiler-plugin-embeddable:$v").apply { isTransitive = false },
    )
}

fun snapshot(task: String, file: String, paths: Map<String, Map<String, Configuration>>) = tasks.register(task) {
    val destination = layout.buildDirectory.file(file)
    val resolved = paths.mapValues { (_, variants) -> variants.mapValues { (_, configuration) ->
        configuration.elements.map { files -> files.joinToString(File.pathSeparator) { it.asFile.absolutePath } }
    }}
    inputs.properties(resolved.flatMap { (v, row) -> row.map { (name, value) -> "$v-$name" to value } }.toMap())
    outputs.file(destination)
    doLast {
        val content = resolved.mapValues { (_, row) -> row.mapValues { (_, value) -> value.get() } }
        destination.get().asFile.writeText(JsonOutput.toJson(content))
    }
}

snapshot("mutationInputs", "inputs.json", paths)
val publishedPlugin = jars("io.heapy.reflekt:reflekt-compiler-k250:2.0.0-SNAPSHOT@jar")
snapshot("typeRelationInputs", "type-relations.json", paths.mapValues { (_, cp) ->
    cp + ("plugin" to publishedPlugin) + ("fallback" to jars("io.heapy.reflekt:reflekt-fallback:2.0.0-SNAPSHOT@jar"))
})
snapshot("mutationAdapters", "adapters.json", adapters)
snapshot("mutationJsInputs", "js.json", versions.associateWith { v ->
    mapOf("js" to jars("org.jetbrains.kotlin:kotlin-stdlib-js:$v").apply {
        isTransitive = false
        attributes.attribute(Usage.USAGE_ATTRIBUTE, objects.named(Usage::class.java, "kotlin-runtime"))
    })
})
