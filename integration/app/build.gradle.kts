plugins {
    kotlin("jvm")
    id("io.heapy.reflekt")
    application
}
dependencies {
    implementation(project(":lib"))
    implementation(project(":foreign"))
    testImplementation("io.heapy.reflekt:reflekt-lite:2.0.0-SNAPSHOT")
    testRuntimeOnly(kotlin("metadata-jvm"))
}
application { mainClass = "demo.MainKt" }

tasks.register<JavaExec>("withoutReflect") {
    classpath = sourceSets.main.get().runtimeClasspath
    mainClass = "demo.FastPathKt"
}

reflekt {
    dsl.set(true)
    fallback.set(providers.gradleProperty("fallback").map(String::toBooleanStrict).orElse(true))
    closedWorldMain.set("demo.Closed")
    rewriteReflection.set(providers.gradleProperty("rewrite").map(String::toBooleanStrict).orElse(true))
}

tasks.register<JavaExec>("closedRun") {
    classpath = files(tasks.named("compileReflektBootstrap")) + sourceSets.main.get().runtimeClasspath
    mainClass = "ReflektBootstrap"
}

tasks.register<JavaExec>("examples") {
    classpath = sourceSets.main.get().runtimeClasspath
    mainClass = "examples.ExamplesKt"
}

// Use exactly the same application classes for R8, Native Image and the JVM smoke test.
tasks.register<Sync>("closedClasspath") {
    from(tasks.named("compileReflektBootstrap"))
    from(tasks.jar)
    from(configurations.runtimeClasspath)
    into(layout.buildDirectory.dir("closed"))
}

if (providers.gradleProperty("minimal").isPresent) {
    reflekt {
        indexIncludes.set(setOf(
            "demo.User", "demo.Local", "demo.welcome", "demo.ClosedBody", "demo.ClosedIndexedFailure",
            "examples.Api", "examples.Account", "examples.Greeting",
        ))
    }
}

val loaderFixture = configurations.create("loaderFixture") {
    isTransitive = false
    isCanBeConsumed = false
}
val pluginFallback = configurations.create("pluginFallback") {
    isCanBeConsumed = false
    isTransitive = false
}
dependencies {
    loaderFixture(project(":minimal"))
    pluginFallback("io.heapy.reflekt:reflekt-fallback:2.0.0-SNAPSHOT")
    pluginFallback(kotlin("reflect"))
}
val sharedReferences = reflekt.disabledOptimizations.map { io.heapy.reflekt.Optimization.SHARED_REFERENCES !in it }
tasks.register<JavaExec>("loaderIsolation") {
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass = "containers.LoadersKt"
    // Full caches KClass via SoftReference. Reclaim soft values at GC to test for strong loader roots.
    jvmArgs("-XX:+ClassUnloading", "-XX:-DisableExplicitGC", "-XX:SoftRefLRUPolicyMSPerMB=0")
    inputs.files(loaderFixture, pluginFallback)
    argumentProviders.add(CommandLineArgumentProvider {
        listOf(loaderFixture.singleFile.absolutePath, pluginFallback.asPath, sharedReferences.get().toString())
    })
}
