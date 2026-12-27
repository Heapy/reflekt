plugins {
    kotlin("jvm")
    id("io.heapy.reflekt")
    application
}

project(":legacy") {
    apply(plugin = "java-library")
    apply(plugin = "org.jetbrains.kotlin.jvm")
    dependencies.add("compileOnly", "org.jetbrains.kotlinx:kotlinx.reflect.lite:1.2.0-RC")
}
val sample = providers.gradleProperty("sample").get()
val legacyJar = project(":legacy").tasks.named("jar")
dependencies { implementation(files(legacyJar)) }
reflekt {
    lite.set(true)
    mode.set(io.heapy.reflekt.ReflectionMode.valueOf(providers.gradleProperty("policy").get()))
}
kotlin {
    sourceSets.main {
        kotlin.setSrcDirs(listOf(projectDir))
        kotlin.include("$sample.kt")
        kotlin.include(if (sample == "Real") "Foreign.kt" else "SourceExtensions.kt")
    }
    compilerOptions.freeCompilerArgs.addAll("-Xverify-ir=error", "-P", "plugin:io.heapy.reflekt:traceDecisions=true")
}
application {
    mainClass.set("probe.${sample}Kt")
    applicationDefaultJvmArgs = listOf("-Xverify:all")
}
