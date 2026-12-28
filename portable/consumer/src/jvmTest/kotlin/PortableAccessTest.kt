package sample

import io.heapy.reflekt.portable.catalogOf
import model.Container
import model.PublicTag
import model.Service
import model.SourceService
import model.Visible
import model.privateMarker
import model.sourceMarkers
import kotlin.test.*

class PortableAccessTest {
    @Test fun privateAnnotationAcrossPackages() {
        val catalog = catalogOf(Service::class)
        val entry = assertNotNull(catalog["model.Service"])
        assertEquals(Service::class, entry.type)
        assertIs<Service>(entry.create())
        assertEquals(listOf(Visible::class, privateMarker()), entry.annotations)
        assertEquals(listOf(entry), catalog.annotatedWith(privateMarker()))
    }

    @Test fun selectedEntryRetainsPrivateAnnotations() {
        val entry = catalogOf(Service::class).annotatedWith(Visible::class).single()
        assertEquals(Service::class, entry.type)
        assertEquals(listOf(Visible::class, privateMarker()), entry.annotations)
    }

    @Test fun privateNestedBinaryAnnotation() {
        val catalog = catalogOf(Container.Item::class)
        val entry = catalog.annotatedWith(Container.marker()).single()
        assertEquals(Container.Item::class, entry.type)
        assertEquals(listOf(Container.marker()), entry.annotations)
    }

    @Test fun sourceRetentionAcrossCompilations() {
        val catalog = catalogOf(SourceService::class)
        val entry = catalog.types.single()
        assertEquals(sourceMarkers(), entry.annotations)
        assertEquals(listOf(entry), catalog.annotatedWith(PublicTag::class))
        val selected = catalogOf(SourceService::class).annotatedWith(PublicTag::class)
        assertEquals(sourceMarkers(), selected.single().annotations)
    }

    @Test fun nonExportedJavaAnnotation() {
        val catalog = catalogOf(java.util.Optional::class)
        val marker = java.util.Optional::class.java.declaredAnnotations.single {
            it.annotationClass.java.name == "jdk.internal.ValueBased"
        }.annotationClass
        val entry = catalog.annotatedWith(marker).single()
        assertEquals(java.util.Optional::class, entry.type)
        assertTrue(marker in entry.annotations)
    }

    @Test fun packagePrivateJavaSuperclass() {
        val catalog = catalogOf(java.lang.StringBuilder::class)
        val entry = assertNotNull(catalog["java.lang.StringBuilder"])
        assertTrue(java.lang.StringBuilder::class.java.superclass.kotlin in entry.ancestors)
        assertEquals(listOf(entry), catalog.subtypesOf(CharSequence::class))
        assertIs<java.lang.StringBuilder>(entry.create())
    }

    @Test fun selectedEntryRetainsJavaSuperclass() {
        val entry = catalogOf(java.lang.StringBuilder::class).subtypesOf(CharSequence::class).single()
        assertEquals(java.lang.StringBuilder::class, entry.type)
        assertTrue(java.lang.StringBuilder::class.java.superclass.kotlin in entry.ancestors)
    }
}
