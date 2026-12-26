package sample

import kotlin.test.*

class CatalogTest {
    @Test fun lookup() {
        val catalog = services()
        val services = catalog.subtypesOf(Service::class)
        assertEquals(listOf(Local::class, Greeting::class), services.map { it.type })
        assertEquals(services, catalog.annotatedWith(Registered::class))
        assertEquals(services.map { it.type }, selectedServices().map { it.type })
        assertEquals(services.map { it.type }, selectedByAnnotation().map { it.type })
        assertSame(Local, selectedServices().first().create())
        assertSame(Local, services.single { it.isObject }.create())
        assertEquals(Greeting(), services.single { it.isData }.create())
        assertFalse(catalog["sample.Required"]!!.canCreate)
    }
}
