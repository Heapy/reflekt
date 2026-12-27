package testkit

internal fun isKotlinDownloadFailure(version: String, message: String): Boolean =
    listOf("jvm", "multiplatform").any {
        val plugin = "org.jetbrains.kotlin.$it"
        "could not resolve plugin artifact '$plugin:$plugin.gradle.plugin:$version'" in message
    }

internal fun resolveKotlinPlugins(version: String, wait: (Int) -> Unit, resolve: (Int) -> Unit) {
    for (attempt in 1..3) {
        try {
            resolve(attempt)
            return
        } catch (failure: RuntimeException) {
            if (attempt == 3 || !isKotlinDownloadFailure(version, failure.message.orEmpty())) throw failure
            wait(attempt)
        }
    }
}
