import org.jetbrains.kotlin.compiler.plugin.devkit.BetaAndRc

plugins {
    kotlin("multiplatform")
    pluginDevKit("compiler-plugin")
}
pluginDevKit {
    // Box programs compile against the optional DSL. The consumer plugin adds it only on request.
    companionLibrary(project(":reflekt-dsl"))
    cliVersions(min = "2.4.21", max = "2.5.0", betaAndRc = BetaAndRc.NONE)
    componentRegistrar = "io.heapy.reflekt.plugin.Registrar"
    commandLineProcessor = "io.heapy.reflekt.plugin.Options"
}

kotlin {
    jvmToolchain(17)
    sourceSets.commonTest.dependencies { implementation(kotlin("test")) }
    sourceSets.commonMain { kotlin.srcDirs("../shared", "shared") }
}

val operationTable = tasks.register<JavaExec>("operationTable") {
    val template = rootProject.layout.projectDirectory.file("docs/operations.html")
    val page = layout.buildDirectory.file("capabilities/operations.html")
    inputs.file(template)
    outputs.file(page)
    classpath = tasks.named<Test>("k250Test").get().classpath
    dependsOn("k250TestClasses")
    mainClass.set("io.heapy.reflekt.plugin.CapabilitiesKt")
    args(template.asFile, page.get().asFile)
}

tasks.named("check") { dependsOn(operationTable) }
