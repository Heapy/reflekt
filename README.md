# Reflekt

[Documentation](https://heapy.github.io/reflekt/) · [Consumer app](integration/app/src/main/kotlin/Main.kt) · [Examples without kotlin-reflect](integration/app/src/main/kotlin/FastPath.kt)

Reflekt indexes public Kotlin declarations during K2 compilation. Discover implementations across JVM modules and call them through typed references.

```kotlin
import org.jetbrains.reflekt.Reflekt

interface Plugin { fun install() }
object Logging : Plugin { override fun install() = println("ready") }

fun start() {
    Reflekt.objects().withSuperType<Plugin>().toList()
        .forEach { it.objectInstance.install() }
}
```

The compiler also rewrites supported literal `kotlin.reflect` calls to constants, direct calls and callable references. Dynamic receivers, arbitrary predicates and full reflective invocation can still require `kotlin-reflect`. See [coverage and limitations](https://heapy.github.io/reflekt/#coverage).

## Build and verify

Use JDK 17. Compiler Plugin DevKit builds Kotlin 2.4.21 and 2.5.0 variants from the same sources. The development version is published to a repository under `build/repo` for consumer tests.

```sh
./gradlew build publishAllPublicationsToFixtureRepository
integration/check.sh 2.4.21
integration/check.sh 2.5.0
```

[Setup for a separate project](https://heapy.github.io/reflekt/#start) · [Contributing](docs/contributing.md)

This fork builds on the work of JetBrains Research and Kotless. The [Kotlin 1.8 build](legacy/) is preserved separately for historical tests and migration reference.
