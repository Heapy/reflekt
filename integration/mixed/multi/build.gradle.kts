plugins {
    kotlin("multiplatform")
    id("io.heapy.reflekt.portable")
    id("io.heapy.reflekt")
}

kotlin {
    jvm()
    sourceSets {
        commonMain { kotlin.srcDir("../../../portable/catalog/src/commonMain/kotlin") }
        jvmTest.dependencies { implementation(kotlin("test")) }
    }
}

reflekt { closedWorldMain.set(providers.gradleProperty("entryPoint").orElse("mixed.PlatformKt")) }

val jvmMain = kotlin.targets.getByName("jvm").compilations.getByName("main")
tasks.register<JavaExec>("closedRun") {
    classpath = files(tasks.named("compileReflektBootstrap"), jvmMain.output.allOutputs, jvmMain.runtimeDependencyFiles)
    mainClass.set("ReflektBootstrap")
}
