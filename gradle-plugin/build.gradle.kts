plugins {
    kotlin("jvm")
    id("org.jetbrains.dokka")
    id("com.gradle.plugin-publish") version "2.2.1"
    pluginDevKit("gradle-plugin")
}
pluginDevKit { compilerPlugin(project(":reflekt-compiler")) }
gradlePlugin {
    website.set("https://heapy.github.io/reflekt/")
    vcsUrl.set("https://github.com/Heapy/reflekt.git")
    plugins.configureEach {
        tags.set(listOf("kotlin", "reflection", "k2"))
    }
    plugins.create("portable") {
        displayName = "Reflekt portable catalogs"
        description = "Generate Kotlin Multiplatform catalogs from explicit class literals."
        id = "io.heapy.reflekt.portable"
        implementationClass = "io.heapy.reflekt.PortablePlugin"
    }
    plugins.create("reflekt") {
        displayName = "Reflekt for Kotlin/JVM"
        description = "Generate discovery indexes and lower Kotlin reflection calls during compilation."
        id = "io.heapy.reflekt"
        implementationClass = "io.heapy.reflekt.ReflektPlugin"
    }
}
dependencies {
    compileOnly(kotlin("gradle-plugin"))
    implementation("org.ow2.asm:asm:9.9.1")
    implementation(kotlin("metadata-jvm", "2.4.21"))
}

kotlin {
    sourceSets.main { kotlin.srcDirs("../shared/io/heapy/reflekt/contract", "../compiler/shared") }
}

// The plugin-publish plugin creates a Javadoc archive, but the public API is Kotlin.
java { withJavadocJar() }
tasks.named<org.gradle.jvm.tasks.Jar>("javadocJar") {
    dependsOn("dokkaGeneratePublicationHtml")
    from(layout.buildDirectory.dir("dokka/html"))
}
