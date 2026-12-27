plugins {
    kotlin("multiplatform")
    id("io.heapy.reflekt.portable")
    id("io.heapy.reflekt")
}

kotlin {
    jvm()
    sourceSets {
        commonMain.dependencies { implementation("io.heapy.reflekt:reflekt-portable-jvm:2.0.0-SNAPSHOT") }
        jvmTest.dependencies { implementation(kotlin("test")) }
    }
}

reflekt { closedWorldMain.set(providers.gradleProperty("entryPoint").orElse("mixed.PlatformKt")) }

val jvmMain = kotlin.targets.getByName("jvm").compilations.getByName("main")
tasks.register<JavaExec>("closedRun") {
    classpath = files(tasks.named("compileReflektBootstrap"), jvmMain.output.allOutputs, jvmMain.runtimeDependencyFiles)
    mainClass.set("ReflektBootstrap")
}
