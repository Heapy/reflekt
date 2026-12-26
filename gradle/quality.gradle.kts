import org.gradle.api.attributes.java.TargetJvmEnvironment

// Run the parser separately from the compiler versions under test.
val detektCli = configurations.create("detektCli") {
    isCanBeConsumed = false
    isCanBeResolved = true
    attributes {
        attribute(Attribute.of("org.jetbrains.kotlin.platform.type", String::class.java), "jvm")
        attribute(Category.CATEGORY_ATTRIBUTE, objects.named(Category.LIBRARY))
        attribute(LibraryElements.LIBRARY_ELEMENTS_ATTRIBUTE, objects.named(LibraryElements.JAR))
        attribute(Usage.USAGE_ATTRIBUTE, objects.named(Usage.JAVA_RUNTIME))
        attribute(Bundling.BUNDLING_ATTRIBUTE, objects.named(Bundling.EXTERNAL))
        attribute(TargetJvmEnvironment.TARGET_JVM_ENVIRONMENT_ATTRIBUTE, objects.named(TargetJvmEnvironment.STANDARD_JVM))
    }
}
dependencies.add(detektCli.name, "dev.detekt:detekt-cli:2.0.0-alpha.8")

val sources = listOf("compiler/src/commonMain", "compiler/shared", "shared", "portable/catalog/src/commonMain") +
    listOf("core", "runtime", "lite", "dsl", "fallback", "gradle-plugin").map { "$it/src/main" }

val detekt = tasks.register<JavaExec>("detekt") {
    group = "verification"
    description = "Check complexity of handwritten Kotlin sources."
    classpath = detektCli
    mainClass.set("dev.detekt.cli.Main")
    for (source in sources) args("--input", source)
    args("--config", "gradle/detekt.yml",
        "--report", "sarif:build/reports/detekt/results.sarif")
    inputs.files(sources).withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.file("gradle/detekt.yml")
    outputs.file(layout.buildDirectory.file("reports/detekt/results.sarif"))
}

tasks.named("check") { dependsOn(detekt) }
