plugins {
    kotlin("jvm")
    `java-library`
    `maven-publish`
}

kotlin {
    // Avoid a separate string concatenation bootstrap at each diagnostic site.
    compilerOptions.freeCompilerArgs.add("-Xstring-concat=inline")
    compilerOptions.jvmDefault.set(org.jetbrains.kotlin.gradle.dsl.JvmDefaultMode.NO_COMPATIBILITY)
    sourceSets.main { kotlin.srcDir("../shared") }
    // Cross-check the emitter's storage plan against the actual registration methods.
    sourceSets.test { kotlin.srcDir("../compiler/src/commonMain/kotlin/io/heapy/reflekt/model") }
}

// Make Full available only to isolated consumer loaders. The core test JVM
// must keep exercising the standard library's reflection stubs.
val testMirror = configurations.create("testMirror") {
    isCanBeConsumed = false
    isTransitive = false
}
configurations.testCompileOnly { extendsFrom(testMirror) }

dependencies {
    add(testMirror.name, kotlin("reflect"))
    testImplementation(kotlin("test"))
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.processTestResources {
    from(testMirror) {
        into("isolated")
        rename { "kotlin-reflect.jar" }
    }
}

java { withSourcesJar() }
publishing { publications.create<MavenPublication>("core") { from(components["java"]) } }
tasks.test { useJUnitPlatform() }

tasks.register<Test>("jdk25Test") {
    description = "Run core contracts against the JDK 25 class library, including sequenced collections."
    group = "verification"
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    javaLauncher.set(javaToolchains.launcherFor { languageVersion.set(JavaLanguageVersion.of(25)) })
    useJUnitPlatform()
}

tasks.register<Test>("collisionTest") {
    description = "Run callable identity tests under forced identity hash collisions on HotSpot."
    group = "verification"
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    useJUnitPlatform()
    filter {
        includeTestsMatching("io.heapy.reflekt.CallableCacheTest")
        includeTestsMatching("io.heapy.reflekt.CacheContractTest")
        includeTestsMatching("io.heapy.reflekt.CallableRoutingTest")
    }
    jvmArgs("-XX:+UnlockExperimentalVMOptions", "-XX:hashCode=2")
    systemProperty("reflekt.verifyIdentityCollisions", "true")
}
