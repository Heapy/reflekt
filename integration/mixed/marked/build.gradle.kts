plugins {
    kotlin("jvm")
    id("io.heapy.reflekt.portable")
}

dependencies { compileOnly(project(":markers")) }
