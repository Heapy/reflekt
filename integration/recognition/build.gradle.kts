plugins {
    kotlin("jvm")
    id("io.heapy.reflekt")
    application
}

project(":legacy") { apply(plugin = "java-library") }
val sample = providers.gradleProperty("sample").get()
if (sample == "Real") dependencies { implementation(project(":legacy")) }
reflekt {
    lite.set(true)
    mode.set(io.heapy.reflekt.ReflectionMode.valueOf(providers.gradleProperty("policy").get()))
}
kotlin {
    sourceSets.main {
        kotlin.setSrcDirs(listOf(projectDir))
        kotlin.include("$sample.kt")
        if (sample == "Real") kotlin.include("Foreign.kt")
    }
    compilerOptions.freeCompilerArgs.addAll("-Xverify-ir=error", "-P", "plugin:io.heapy.reflekt:traceDecisions=true")
}
application {
    mainClass.set("probe.${sample}Kt")
    applicationDefaultJvmArgs = listOf("-Xverify:all")
}
