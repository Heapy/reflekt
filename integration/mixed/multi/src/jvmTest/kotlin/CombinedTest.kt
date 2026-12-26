package mixed

import kotlin.test.*

class CombinedTest {
    @Test fun bothExtensionsRunOnTheJvmCompilation() {
        val loader = Common::class.java.classLoader
        assertNull(loader.getResource("kotlin/reflect/full/KClasses.class"))
        assertNull(loader.getResource("kotlinx/reflect/lite/KClass.class"))
        assertEquals(Common::class, shared()["mixed.Common"]?.type)
        assertEquals(42, build(Common::class).number)
        assertEquals("JVM", build(Platform::class).name)
    }
}
