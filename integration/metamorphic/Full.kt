fun full() {
    common()
    val owner = Subject(11)
    observe("p0", "bound") {
        val bound = owner::combine
        val unbound = Subject::combine
        val b = bound.parameters
        val u = unbound.parameters
        val text = "input"
        val expected = owner.combine(text, -3)
        bound.call(text, -3) == expected &&
            unbound.call(owner, text, -3) == expected &&
            bound.callBy(mapOf(b[1] to -3, b[0] to text)) == expected &&
            unbound.callBy(mapOf(u[1] to text, u[0] to owner, u[2] to -3)) == expected
    }
    observe("p0", "bound-property") {
        val bound = owner::number
        val unbound = Subject::number
        bound.call() == unbound.call(owner) && bound.call() == owner.number
    }
    observe("p0", "bound-suspend") {
        val bound = owner::later
        val unbound = Subject::later
        val a = bound.callSuspend(4)
        val b = unbound.callSuspend(owner, 4)
        val c = bound.callSuspendBy(mapOf(bound.parameters.single() to 4))
        val params = unbound.parameters
        val d = unbound.callSuspendBy(mapOf(params.last() to 4, params.first() to owner))
        a == b && b == c && c == d && d == 15
    }
    observe("p0", "bound-write") {
        val slot = Slot(null)
        val bound = slot::value
        val plain = Slot::value
        val first = bound.setter.call("changed")
        val read = plain.getter.call(slot)
        val second = plain.setter.call(slot, null)
        first == second && read == "changed" && bound.getter.call() == null
    }
    observe("p0", "throws.bound-receiver") {
        badReceiver()::traced.call(step("unexpected", 1))
    }
    observe("p0", "throws.bound-argument") {
        step("receiver", owner)::traced.call(badArgument())
    }
    observe("p0", "members") {
        val type = Subject::class
        val declared = type.declaredMembers
        val complete = type.members
        declared.any { it.name == "combine" } && declared.any { it.name == "number" } &&
            complete.any { it.name == "inherited" } && declared.none { it.name == "inherited" } &&
            declared.all { it in complete }
    }
    observe("p0", "hash") {
        fun agrees(a: KCallable<*>, b: KCallable<*>) =
            a == b && b == a && a.hashCode() == b.hashCode()
        agrees(owner::combine, owner::combine) && agrees(Subject::combine, Subject::combine) &&
            agrees(owner::number, owner::number) && agrees(Subject::number, Subject::number) &&
            agrees(::Subject, ::Subject) &&
            agrees(Subject::combine, Subject::class.members.single { it.name == "combine" })
    }
    observe("p0", "property") {
        val value = Subject::class.memberProperties.elementAt(step("index", 0))
        value.name == "number" && value.get(owner) == owner.number
    }
    checkTypes()
}

private fun checkTypes() {
    val types = listOf(
        typeOf<Subject>(), typeOf<Middle>(), typeOf<Base>(), typeOf<Any>(),
        typeOf<Subject?>(), typeOf<Base?>(), typeOf<Any?>(),
        typeOf<Source<Subject>>(), typeOf<Source<Middle>>(), typeOf<Source<Base?>>(), typeOf<Source<*>>(),
        typeOf<Sink<Base>>(), typeOf<Sink<Middle>>(), typeOf<Sink<Subject>>(),
        typeOf<List<String>>(), typeOf<List<CharSequence?>>(), typeOf<List<*>>(),
        typeOf<MutableList<out String?>>(), typeOf<MutableList<out CharSequence?>>(), typeOf<MutableList<*>>(),
    )
    val sub = types.map { left -> types.map { right -> left.isSubtypeOf(right) } }
    // Anchor both truth values. Constant relations can otherwise satisfy the abstract laws.
    observe("p0", "anchors") {
        sub[0][2] && !sub[2][0] && sub[0][4] && !sub[4][0] &&
            sub[7][9] && !sub[9][7] && sub[11][13] && !sub[13][11] &&
            sub[14][16] && !sub[16][14]
    }
    observe("p0", "reflexive") {
        for (i in types.indices) if (!sub[i][i]) return@observe listOf(false, i)
        true
    }
    observe("p0", "transitive") {
        for (i in types.indices) for (j in types.indices) if (sub[i][j]) {
            for (k in types.indices) if (sub[j][k] && !sub[i][k]) return@observe listOf(false, i, j, k)
        }
        true
    }
    observe("p0", "opposite") {
        for (i in types.indices) for (j in types.indices) {
            if (sub[i][j] != types[j].isSupertypeOf(types[i])) return@observe listOf(false, i, j)
        }
        true
    }
}
