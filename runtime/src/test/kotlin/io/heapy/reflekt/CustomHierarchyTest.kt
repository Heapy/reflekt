package io.heapy.reflekt

import io.heapy.reflekt.model.ClassOperation
import io.heapy.reflekt.runtime.indexedClassValue
import kotlin.reflect.*
import kotlin.test.*

class CustomHierarchyTest {
    private open class Node(val id: String, val log: MutableList<String>) : KClass<String> by String::class {
        val edges = mutableListOf<KType>()
        override val supertypes: List<KType> get() = edges.also { log += id }
        override fun hashCode(): Int = error("Unexpected class hash")
        override fun equals(other: Any?): Boolean = error("Unexpected class equality")
    }

    private class Edge(val owner: Node) : KType by typeOf<String>() {
        override val classifier get() = owner.also { owner.log += "${owner.id}.class" }
        override val arguments get() = emptyList<KTypeProjection>().also { owner.log += "${owner.id}.args" }
    }

    @Test fun bothClosuresVisitDistinctTypesInDepthFirstOrder() {
        val log = mutableListOf<String>()
        val root = Node("root", log)
        val left = Edge(Node("left", log))
        val right = Edge(Node("right", log))
        val shared = Edge(Node("shared", log))
        root.edges.addAll(listOf(left, right, left))
        left.owner.edges += shared
        right.owner.edges += shared
        shared.owner.edges += left
        val visits = listOf("root", "left.class", "left", "left.args", "shared.class", "shared", "shared.args",
            "right.class", "right", "right.args")
        val types = indexedClassValue(root, ClassOperation.ALL_SUPERTYPES)
        assertEquals(listOf(left, shared, right), types)
        assertEquals(visits, log)
        log.clear()
        val classes = (indexedClassValue(root, ClassOperation.ALL_SUPERCLASSES) as Collection<*>).toList()
        assertEquals(3, classes.size)
        assertSame(left.owner, classes[0])
        assertSame(shared.owner, classes[1])
        assertSame(right.owner, classes[2])
        assertEquals(visits + listOf("left.class", "shared.class", "right.class"), log)
    }

    @Test fun parentFailureStopsBeforeLaterEdges() {
        val log = mutableListOf<String>()
        val root = Node("root", log)
        val failure = IllegalStateException("parents")
        val broken = object : Node("broken", log) {
            override val supertypes: List<KType> get() = throw failure
        }
        root.edges.addAll(listOf(Edge(broken), Edge(Node("later", log))))
        assertSame(failure, assertFailsWith<IllegalStateException> {
            indexedClassValue(root, ClassOperation.ALL_SUPERTYPES)
        })
        assertEquals(listOf("root", "broken.class"), log)
    }
}
