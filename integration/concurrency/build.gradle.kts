plugins { kotlin("jvm") version "2.5.0" }

val core = file(providers.gradleProperty("coreJar").get())
kotlin.compilerOptions.freeCompilerArgs.add("-Xfriend-paths=$core")
kotlin.sourceSets.main { kotlin.srcDir("support") }

// Keep Lincheck's instrumentation and kotlin-reflect out of the JCStress JVM.
val lincheck = configurations.create("lincheck") {
    extendsFrom(configurations.runtimeClasspath.get())
    isCanBeConsumed = false
}
dependencies {
    implementation(files(core))
    val jcstress = "org.openjdk.jcstress:jcstress-core:0.16"
    implementation(jcstress)
    annotationProcessor(jcstress)
    val checker = "org.jetbrains.lincheck:lincheck:4.0"
    compileOnly(checker)
    add(lincheck.name, checker)
}

val classes = sourceSets.main.get().output
val runtime = sourceSets.main.get().runtimeClasspath
tasks.register("classpaths") {
    dependsOn("classes")
    val target = layout.buildDirectory
    doLast {
        target.get().asFile.mkdirs()
        target.file("jcstress.cp").get().asFile.writeText(runtime.asPath)
        target.file("lincheck.cp").get().asFile.writeText((classes + lincheck).asPath)
    }
}
