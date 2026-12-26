plugins {
    kotlin("jvm")
    pluginDevKit("gradle-plugin")
}
pluginDevKit { compilerPlugin(project(":compiler")) }
gradlePlugin {
    plugins.create("portable") {
        id = "org.jetbrains.reflekt.portable"
        implementationClass = "org.jetbrains.reflekt.PortablePlugin"
    }
    plugins.create("reflekt") {
        id = "org.jetbrains.reflekt"
        implementationClass = "org.jetbrains.reflekt.ReflektPlugin"
    }
}
dependencies { compileOnly(kotlin("gradle-plugin")) }

kotlin { jvmToolchain(17) }
