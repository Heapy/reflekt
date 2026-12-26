plugins {
    kotlin("jvm")
    pluginDevKit("gradle-plugin")
}
pluginDevKit { compilerPlugin(project(":compiler")) }
gradlePlugin {
    plugins.create("portable") {
        id = "io.heapy.reflekt.portable"
        implementationClass = "io.heapy.reflekt.PortablePlugin"
    }
    plugins.create("reflekt") {
        id = "io.heapy.reflekt"
        implementationClass = "io.heapy.reflekt.ReflektPlugin"
    }
}
dependencies { compileOnly(kotlin("gradle-plugin")) }

kotlin { jvmToolchain(17) }
