package io.heapy.reflekt.plugin

import io.heapy.reflekt.plugin.analysis.containsEnumArray
import kotlin.test.*
import org.jetbrains.kotlin.builtins.DefaultBuiltIns
import org.jetbrains.kotlin.descriptors.ClassKind
import org.jetbrains.kotlin.ir.builders.declarations.*
import org.jetbrains.kotlin.ir.declarations.IrClass
import org.jetbrains.kotlin.ir.declarations.impl.*
import org.jetbrains.kotlin.ir.symbols.impl.IrFileSymbolImpl
import org.jetbrains.kotlin.ir.types.*
import org.jetbrains.kotlin.ir.util.*
import org.jetbrains.kotlin.name.FqName
import org.jetbrains.kotlin.name.Name

class AnnotationGraphTest {
    private val source = IrFileImpl(
        NaiveSourceBasedFileEntryImpl("Types.kt", intArrayOf(0), 0, 0), IrFileSymbolImpl(), FqName("kotlin"),
        IrModuleFragmentImpl(DefaultBuiltIns.Instance.builtInsModule),
    )

    private fun type(label: String, kind: ClassKind) = IrFactoryImpl.buildClass {
        name = Name.identifier(label)
        this.kind = kind
    }.apply {
        parent = this@AnnotationGraphTest.source
        createThisReceiverParameter()
    }

    private fun annotation(label: String, vararg fields: IrType): IrType {
        val owner = type(label, ClassKind.ANNOTATION_CLASS)
        val ctor = owner.addConstructor { isPrimary = true }
        for ((i, field) in fields.withIndex()) ctor.addValueParameter("field$i", field)
        return owner.defaultType
    }

    @Test fun sharedDefaultsVisitEachEdgeOnce() {
        var root = annotation("Leaf")
        for (i in 1..15) root = annotation("A$i", root, root)
        val visits = object : HashSet<Pair<IrClass, Boolean>>() {
            var attempts = 0
            override fun add(element: Pair<IrClass, Boolean>): Boolean {
                attempts++
                return super.add(element)
            }
        }
        assertFalse(root.containsEnumArray(visited = visits))
        assertEquals(16, visits.size)
        assertEquals(31, visits.attempts)
    }

    @Test fun anArrayCanReachAnEnumSeenFirstOutsideAnArray() {
        val mode = type("Mode", ClassKind.ENUM_CLASS).defaultType
        val leaf = annotation("Leaf", mode)
        val array = type("Array", ClassKind.CLASS).typeWith(leaf)
        assertFalse(leaf.containsEnumArray())
        assertTrue(annotation("Root", leaf, array).containsEnumArray())
    }
}
