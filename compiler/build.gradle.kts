import java.nio.file.Files
import org.jetbrains.kotlin.compiler.plugin.devkit.BetaAndRc
import org.jetbrains.kotlin.compiler.plugin.devkit.DevKitTarget
import org.jetbrains.kotlin.gradle.plugin.KotlinPlatformType

plugins {
    kotlin("multiplatform")
    pluginDevKit("compiler-plugin")
}

val supportedKotlin = listOf("2.4.21", "2.5.0")

pluginDevKit {
    // Box programs compile against the optional DSL. The consumer plugin adds it only on request.
    companionLibrary(project(":reflekt-dsl"))
    cliVersions(min = supportedKotlin.first(), max = supportedKotlin.last(), betaAndRc = BetaAndRc.NONE)
    // Inline IR copies must be compiled against the preview's own symbol-remapper ABI.
    providers.gradleProperty("reflektEapCompiler").orNull?.let { preview ->
        testAgainst(preview) { main { kotlin.srcDir("src/k250Main/kotlin") } }
    }
    componentRegistrar = "io.heapy.reflekt.plugin.Registrar"
    commandLineProcessor = "io.heapy.reflekt.plugin.Options"
}

// DevKit 0.2.3 writes a package-specific source but caches the entire output tree.
tasks.named("generateEntryPointSource") {
    doFirst {
        outputs.files.asFileTree.matching { include("**/DevKitEntryPoint.kt") }.forEach { Files.delete(it.toPath()) }
    }
}

kotlin {
    jvmToolchain(17)
    targets.withType<DevKitTarget>().configureEach {
        main { kotlin.srcDir("src/$name/kotlin") }
    }
    sourceSets.commonTest.dependencies {
        implementation(kotlin("test"))
        implementation(kotlin("metadata-jvm", supportedKotlin.first()))
        implementation("org.ow2.asm:asm-tree:9.9.1")
    }
    sourceSets.commonMain { kotlin.srcDirs("../shared", "shared") }
}

// DevKit delegates binary variants to the versioned artifact. Publish common sources on the root coordinate too.
tasks.named<org.gradle.jvm.tasks.Jar>("sourcesJar") {
    from(kotlin.sourceSets.named("commonMain").map { it.kotlin }) { into("commonMain") }
}

// The versioned JAR embeds every DevKit target. KMP includes only the publishing target by default.
val devKitTargets = kotlin.targets.withType<DevKitTarget>()
tasks.withType<org.gradle.jvm.tasks.Jar>().configureEach {
    if (name.endsWith("SourcesJar")) {
        for (target in devKitTargets) {
            if (name != "${target.name}SourcesJar") from(target.main.kotlin) { into(target.main.name) }
        }
    }
}

val operationTable = tasks.register<JavaExec>("operationTable") {
    val template = rootProject.layout.projectDirectory.file("docs/operations.html")
    val page = layout.buildDirectory.file("capabilities/operations.html")
    inputs.file(template)
    outputs.file(page)
    classpath = tasks.named<Test>("k250Test").get().classpath
    dependsOn("k250TestClasses")
    mainClass.set("io.heapy.reflekt.plugin.CapabilitiesKt")
    inputs.property("versions", supportedKotlin)
    args(template.asFile, page.get().asFile)
    args(supportedKotlin)
}

// Inspect release artifacts independently of the compiler and test runner classpaths.
val verifyOperations = tasks.register("checkOperationRegistry") { group = "verification" }
for (target in supportedKotlin) {
    val suffix = target.replace(".", "")
    val libraries = configurations.create("apiSurface$suffix") {
        isCanBeConsumed = false
        attributes {
            attribute(KotlinPlatformType.attribute, KotlinPlatformType.jvm)
            attribute(Usage.USAGE_ATTRIBUTE, objects.named(Usage.JAVA_RUNTIME))
            attribute(Category.CATEGORY_ATTRIBUTE, objects.named(Category.LIBRARY))
            attribute(LibraryElements.LIBRARY_ELEMENTS_ATTRIBUTE, objects.named(LibraryElements.JAR))
        }
        resolutionStrategy.force("org.jetbrains.kotlin:kotlin-stdlib:$target", "org.jetbrains.kotlin:kotlin-reflect:$target")
    }
    dependencies {
        add(libraries.name, kotlin("reflect", target))
        add(libraries.name, project(":reflekt-dsl"))
        add(libraries.name, project(":reflekt-lite"))
    }
    val verify = tasks.register<JavaExec>("checkOperationRegistry$suffix") {
        group = "verification"
        classpath = tasks.named<Test>("k250Test").get().classpath
        val surface = libraries.incoming.files
        dependsOn("k250TestClasses", surface)
        inputs.files(surface)
        val inventory = layout.buildDirectory.file("capabilities/operations-$target.tsv")
        outputs.file(inventory)
        args(target, inventory.get().asFile)
        mainClass.set("io.heapy.reflekt.plugin.linkage.RegistryLinkageKt")
        argumentProviders.add(CommandLineArgumentProvider { surface.files.map { it.absolutePath } })
    }
    verifyOperations.configure { dependsOn(verify) }
}
operationTable.configure { dependsOn(verifyOperations) }
tasks.named("check") { dependsOn(operationTable) }
