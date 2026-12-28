# Reflekt

[Documentation](https://heapy.github.io/reflekt/) · [JVM benchmarks](https://heapy.github.io/reflekt/performance.html) · [Consumer app](integration/app/src/main/kotlin/Main.kt) · [Examples without kotlin-reflect](integration/app/src/main/kotlin/FastPath.kt)

Reflekt indexes public Kotlin declarations during K2 compilation. Apply `io.heapy.reflekt` to indexed modules. Enable `reflekt { dsl.set(true) }` in modules that use the discovery DSL.

```kotlin
import io.heapy.reflekt.Reflekt

interface Plugin { fun install() }
object Logging : Plugin { override fun install() = println("ready") }

fun start() {
    Reflekt.objects().withSuperType<Plugin>().toList()
        .forEach { it.objectInstance.install() }
}
```

Use `Reflekt.findClass`, `inPackage`, `subtypesOf` and `annotatedWith` for direct `KClass` queries. The compiler folds literal `kotlin.reflect` calls and routes supported dynamic calls through lazy metadata. [These tests](integration/app/src/main/kotlin/Dynamic.kt) run constructors, bound methods, properties and `callBy` without `kotlin-reflect`. Enable `reflekt { fallback.set(true) }` for unindexed types and unsupported operations. See [coverage and limitations](https://heapy.github.io/reflekt/#coverage).

## Build and verify

Use JDK 17. Compiler Plugin DevKit builds Kotlin 2.4.21 and 2.5.0 variants from the same sources. The development version is published to a repository under `build/repo` for consumer tests.

```sh
./gradlew build publishAllPublicationsToFixtureRepository
integration/check.sh 2.4.21
integration/check.sh 2.5.0
```

For Kotlin Multiplatform, [publish the portable catalog](https://heapy.github.io/reflekt/#portable) separately with the Kotlin version used by your application. The JVM build does not require Kotlin/Native.

[Setup for a separate project](https://heapy.github.io/reflekt/#start) · [Migration guide](https://heapy.github.io/reflekt/migration.html) · [Delivery plan](docs/roadmap.md) · [Architecture](docs/architecture.md) · [Quality and reliability](docs/quality-and-reliability.md) · [Contributing](docs/contributing.md)

This fork builds on the work of JetBrains Research and Kotless. The [Kotlin 1.8 build](legacy/) is preserved separately for historical tests and migration reference.
