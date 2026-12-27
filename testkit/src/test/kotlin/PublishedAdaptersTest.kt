package testkit

import org.gradle.testkit.runner.TaskOutcome.SUCCESS
import org.gradle.testkit.runner.TaskOutcome.UP_TO_DATE
import kotlin.test.Test
import kotlin.test.assertContains

class PublishedAdaptersTest {
    @Test
    fun publishedPluginWiresIndependentProviders() {
        val consumer = Consumer("adapters")
        fun verify(full: Boolean, lite: Boolean, recompile: Boolean) {
            val result = consumer.run(
                "full-$full-lite-$lite", "run", "--no-build-cache", "-PuseFull=$full", "-PuseLite=$lite",
            )
            val outcome = if (recompile) SUCCESS else UP_TO_DATE
            result.expect(":compileKotlin", outcome)
            result.expect(":indexReflekt", outcome)
            result.expect(":run", SUCCESS)
            assertContains(result.output, "ADAPTERS ${consumer.compiler} full=$full lite=$lite")
        }
        verify(full = false, lite = false, recompile = true)
        verify(full = true, lite = false, recompile = false)
        verify(full = true, lite = true, recompile = true)
        verify(full = false, lite = true, recompile = false)
    }
}
