"""Render one typed program once. Both reference engines compile exactly these files."""
from dataclasses import dataclass, field
from pathlib import Path
from textwrap import dedent, indent

from generate import Program

HERE = Path(__file__).parent
SURFACES = ("full", "lite")
IMPORTS = {
    "full": """import kotlin.reflect.*
import kotlin.reflect.full.*
import kotlin.reflect.jvm.isAccessible""",
    "lite": """import kotlinx.reflect.lite.*
import kotlinx.reflect.lite.full.*
import kotlinx.reflect.lite.jvm.kotlin as asLite""",
}


@dataclass
class Samples:
    model: str
    helper: str = ""
    full: dict[str, str] = field(default_factory=dict)
    lite: dict[str, str] = field(default_factory=dict)

    def both(self, label: str, code: str):
        self.full[label] = code
        self.lite[label] = code.replace("::class", "::class.java.asLite")

    def render(self, key: str, surface: str) -> str:
        # Keep Full calls with the declarations so literal optimizations are actually eligible.
        definitions = dedent(self.model).strip() if surface == "full" else ""
        checks = getattr(self, surface)
        lines = [f"package generated.{key}", "", "import harness.*"]
        if not checks:
            return "\n".join([*lines, "", definitions, ""])
        lines.extend([IMPORTS[surface], "", definitions, dedent(self.helper).strip(), f"fun {surface}() {{"])
        for label, code in checks.items():
            lines.extend([f'    observe("{key}", "{label}") {{', indent(dedent(code).strip(), "        "), "    }"])
        return "\n".join(lines + ["}", ""])


def hierarchy(p: Program) -> Samples:
    dispatch = "dispatch" in p.features
    contract = "interface Contract { fun accept(value: String): String }" if dispatch and "interface" in p.features else ""
    target = " : Contract" if contract else ""
    prefix = "override" if contract else "open"
    rows = [contract, f"open class Root{target} {{"]
    if dispatch:
        rows.append(f'    {prefix} fun accept(value: String) = step("base", "$value-{p.salt}")')
    if "read" in p.features:
        rows.append(f'    fun read() = step("read", {p.salt})')
    if "overload" in p.features:
        rows.insert(0, "class Token(val id: Int)")
        rows.append('    fun choose(value: String) = step("choice", value)')
        rows.append(f'    fun choose(value: Token) = step("overload", value.id + {p.salt})')
    if "property" in p.features:
        rows.append(f'    val size get() = step("size", {p.salt})')
    rows.append("}")
    previous = "Root"
    for level in range(1, p.depth + 1):
        layer = f"Level{level}" if level < p.depth else "Subject"
        modifier = "open " if level < p.depth else ""
        rows.append(f"{modifier}class {layer} : {previous}() {{")
        if dispatch and "override" in p.features and (level + p.salt) % 2 == 0:
            rows.append(f'    override fun accept(value: String) = step("level{level}", super.accept(value) + "!")')
        rows.append("}")
        previous = layer
    s = Samples("\n".join(rows))
    s.both("modifiers", "listOf(Subject::class.isFinal, Subject::class.isOpen, Root::class.isOpen)")
    if dispatch:
        s.both("dispatch", """
            val functions = step("class", Subject::class).members.filter { it.name == "accept" }
            val text = functions.single { it.parameters.last().type.classifier == String::class }
            val result = text.call(step("receiver", Subject()), step("argument", "word"))
            listOf(result, text.isOpen, text.parameters.map { it.name })
        """)
    if "read" in p.features:
        s.both("literal", 'Subject::class.members.single { it.name == "read" }.call(step("receiver", Subject()))')
    s.both("throws.lookup", """
        step("class", Subject::class).members.single { it.name == "absent" }.call(step("unexpected", Subject()))
    """)
    if "overload" in p.features:
        s.both("overload", """
            val method = Root::class.members.single {
                it.name == "choose" && it.parameters.last().type.classifier == Token::class
            }
            method.callBy(mapOf(method.parameters[0] to Subject(), method.parameters[1] to step("argument", Token(4))))
        """)
        s.both("throws.ambiguous", """
            Root::class.members.single { it.name == "choose" }.call(step("unexpected", Subject()))
        """)
        # Lite's inherited overloads are checked in the versioned LiteBoundary fixture.
        s.full["inherited"] = s.full["overload"].replace("Root::class", "Subject::class")
    if "property" in p.features:
        s.both("property", 'Subject::class.members.single { it.name == "size" }.call(Subject())')
    return s


def types(p: Program) -> Samples:
    value = "T?" if p.nullable else "T"
    for i in range(p.nesting):
        value = f"List<{value}>" if (i + p.salt) % 2 else f"Map<String, {value}>"
    if "projection" in p.features:
        value = f"MutableList<out {value}>"
    bound = " : CharSequence" if "bound" in p.features else ""
    model = [f"class Shape<T{bound}>(val seed: T) {{",
             f'    fun complex(input: {value}): {value} = step("complex", input)',
             '    fun <R : T> echo(input: R): R = step("generic", input)']
    if "star" in p.features:
        model.append("    fun stars(): List<*> = listOf(seed)")
    if "variance" in p.features:
        model.append("    fun write(target: MutableList<in String>) { target.add(seed.toString()) }")
    model.append("}")
    if "variance" in p.features:
        model.extend(["interface Source<out E>", "interface Sink<in E>"])
    if "substitution" in p.features:
        element = "String?" if p.nullable else "String"
        argument = "null" if p.nullable and p.salt % 2 == 0 else f'"{p.salt}"'
        for _ in range(p.nesting):
            element = f"List<{element}>"
            argument = f"listOf({argument})"
        model.extend(['open class Parent<V> { fun inherited(value: V) = step("inherited", value) }',
                      f"class Specialized : Parent<{element}>()"])
    s = Samples("\n".join(model), """
        private fun shape(type: KType): String {
            val name = when (val c = type.classifier) {
                is KClass<*> -> c.simpleName
                is KTypeParameter -> c.name
                else -> "?"
            }
            val args = type.arguments.joinToString { projection ->
                val t = projection.type
                if (t == null) "*" else projection.variance.toString() + ":" + shape(t)
            }
            return "$name<$args>" + if (type.isMarkedNullable) "?" else ""
        }
    """)
    s.both("nested", """
        val fn = Shape::class.members.single { it.name == "complex" }
        listOf(shape(fn.returnType), shape(fn.parameters.last().type))
    """)
    s.both("generic", f"""
        val fn = Shape::class.members.single {{ it.name == "echo" }}
        listOf(fn.typeParameters.map {{ it.name }}, shape(fn.returnType),
            fn.call(step("receiver", Shape("value")), step("argument", "{p.salt}")))
    """)
    s.full["bounds"] = """
        val parameter = Shape::class.typeParameters.single()
        listOf(parameter.name, parameter.variance.name, parameter.upperBounds.map { shape(it) })
    """
    if "substitution" in p.features:
        s.both("inherited", f"""
            val fn = Specialized::class.members.single {{ it.name == "inherited" }}
            fn.call(step("owner", Specialized()), step("argument", {argument}))
        """)
        # Lite leaves the inherited V unsubstituted. Pin that exact shape in LiteBoundary.kt.
        s.full["substitution"] = """
            val fn = Specialized::class.members.single { it.name == "inherited" }
            listOf(shape(fn.returnType), shape(fn.parameters.last().type))
        """
    if "star" in p.features:
        s.both("stars", 'shape(Shape::class.members.single { it.name == "stars" }.returnType)')
    if "variance" in p.features:
        s.both("projection", 'shape(Shape::class.members.single { it.name == "write" }.parameters.last().type)')
        s.full["relations"] = """
            listOf(typeOf<Source<String>>().isSubtypeOf(typeOf<Source<CharSequence?>>()),
                typeOf<Sink<String>>().isSupertypeOf(typeOf<Sink<CharSequence>>()),
                typeOf<Source<String?>>().isSubtypeOf(typeOf<Source<String>>()),
                typeOf<Source<*>>().isSupertypeOf(typeOf<Source<String>>()))
        """
    return s


def parameters(p: Program) -> tuple[str, str]:
    return (", ".join(f"p{i}: Int = next({i})" for i in p.arguments),
            ", ".join(f"p{i}" for i in p.arguments))


def arguments(p: Program, receiver: str, supplied: tuple[int, ...]) -> str:
    rows = [f'put(fn.parameters[0], step("receiver", {receiver}))']
    positions = {i: slot for slot, i in enumerate(p.arguments, 1)}
    for i in supplied:
        rows.append(f'put(fn.parameters[{positions[i]}], step("arg{i}", -{i}))')
    return "buildMap { " + "; ".join(rows) + " }"


def outer(p: Program) -> Samples:
    params, values = parameters(p)
    nest = 'class Nested(val index: Int = step("nested-default", 5))' if "nested" in p.features else ""
    ticket = """
        @JvmInline value class Ticket(val id: Int)
        class Gate {
            fun echo(ticket: Ticket) = step("box", Ticket(ticket.id + 1))
        }
    """ if "value" in p.features else ""
    s = Samples(f"""
        class Host(val seed: Int) {{
            var count = 0
            fun next(index: Int) = step("default$index", seed + ++count)
            inner class Item({params}) {{
                val result = step("body", listOf<Int>({values}))
                fun read(delta: Int = next(99)) = step("read", seed + delta)
            }}
            {nest}
        }}
        {ticket.strip()}
    """)
    args = arguments(p, "host", p.supplied if "default" in p.features else p.arguments)
    s.both("inner-parameters", """
        val type = Host.Item::class
        listOf(type.isInner, type.primaryConstructor!!.parameters.map { listOf(it.kind.name, it.name, it.isOptional) })
    """)
    # Lite's inner invocation is checked in the versioned LiteBoundary fixture.
    s.full["inner"] = f"""
        val host = Host({p.salt})
        val fn = Host.Item::class.primaryConstructor!!
        val value = fn.callBy({args})
        listOf(value.result, host.count, Host.Item::class.isInner)
    """
    s.both("member", f"""
        val host = Host({p.salt})
        val item = host.Item()
        val method = Host.Item::class.members.single {{ it.name == "read" }}
        listOf(method.callBy(mapOf(method.parameters.first() to item)), host.count)
    """)
    if nest:
        s.both("nested", """
            val nested = Host.Nested::class
            listOf(nested.isInner, nested.primaryConstructor!!.callBy(emptyMap()).index)
        """)
    if ticket:
        s.both("value-flag", "Ticket::class.isValue")
        s.full["boxing"] = f"""
            val fn = Gate::class.members.single {{ it.name == "echo" }}
            val result = fn.call(step("gate", Gate()), step("ticket", Ticket({p.salt})))
            (result as Ticket).id
        """
    return s


def defaults(p: Program) -> Samples:
    params, values = parameters(p)
    vararg = """
        fun mix(text: String? = step("note", "default"), vararg counts: Int): List<Any?> =
            step("mixed", listOf(text, counts.toList()))
    """ if "vararg" in p.features else ""
    extra = ""
    if "secondary" in p.features:
        ctor = ", ".join(f'p{i}: Int = step("ctor{i}", {p.salt + i})' for i in p.arguments)
        extra = f"""
            class Numbers(val result: List<Int>) {{
                constructor({ctor}) : this(step("construct", listOf<Int>({values})))
            }}
        """
    s = Samples(f"""
        class Host(private val offset: Int) {{
            var count = 0
            fun next(index: Int) = step("default$index", offset + ++count)
            fun fold({params}) = step("fold", listOf<Int>({values}))
            {vararg.strip()}
        }}
        {extra.strip()}
    """)
    for label, supplied in (("omitted", ()), ("mixed", p.supplied)):
        s.both(label, f"""
            val fn = Host::class.members.single {{ it.name == "fold" }}
            val host = Host({p.salt})
            listOf(fn.callBy({arguments(p, "host", supplied)}), host.count)
        """)
    if extra:
        s.both("secondary", """
            val fn = Numbers::class.constructors.single { it.parameters.all { it.isOptional } }
            fn.callBy(emptyMap()).result
        """)
    if vararg:
        text = "null" if p.nullable else '"given"'
        s.both("vararg", f"""
            val fn = Host::class.members.single {{ it.name == "mix" }}
            val host = Host({p.salt})
            val params = fn.parameters
            val result = fn.callBy(mapOf(params[0] to step("host", host),
                params[1] to step("value", {text}), params[2] to step("array", intArrayOf(3, 5))))
            listOf(result, params.last().isVararg)
        """)
        s.full["empty-vararg"] = """
            val fn = Host::class.members.single { it.name == "mix" }
            fn.callBy(mapOf(fn.parameters[0] to step("host", Host(0))))
        """
    return s


def suspending(p: Program) -> Samples:
    vararg = "vararg" in p.features
    tail = ", vararg counts: Int" if vararg else ""
    extra = ', step("array", intArrayOf(1, 2))' if vararg else ""
    suffix = ' + counts.sum()' if vararg else ""
    argument = "null" if p.nullable else '"pass"'
    s = Samples(f"""
        class Job {{
            suspend fun send(text: String? = step("default", "ok"){tail}): String {{
                step("enter", Unit)
                if (text == "before") reject("before")
                pause()
                if (text == "after") reject("after")
                return step("done", "$text:{p.salt}"{suffix})
            }}
        }}
        fun badArgument(): String = reject("argument")
    """)
    header = 'val fn = step("class", Job::class).members.single { it.name == "send" }\n'
    s.both("suspend", header +
           f'fn.callSuspend(step("owner", Job()), step("text", {argument}){extra})')
    s.full["suspend-default"] = header + 'fn.callSuspendBy(mapOf(fn.parameters.first() to step("owner", Job())))'
    s.full["suspend-supplied"] = header + f"""
        fn.callSuspendBy(mapOf(fn.parameters[0] to step("owner", Job()), fn.parameters[1] to step("text", {argument})))
    """
    if "bound" in p.features:
        s.full["bound"] = f"""
            val fn = step("receiver", Job())::send
            listOf(fn.callSuspendBy(emptyMap()), fn.callSuspend(step("text", {argument}){extra}), fn.isSuspend)
        """
    if "throw" in p.features:
        for mode in ("before", "after"):
            s.both(f"throws.{mode}", header + f'fn.callSuspend(step("owner", Job()), "{mode}"{extra})')
        s.both("throws.argument", header + f'fn.callSuspend(step("owner", Job()), badArgument(){extra})')
    return s


def access(p: Program) -> Samples:
    delegate = f'val cached by lazy {{ step("initialize", {p.salt}) }}' if "delegate" in p.features else ""
    internal = 'internal fun twice(i: Int) = step("twice", 2 * i)' if "internal" in p.features else ""
    annotations = """
        @Retention(AnnotationRetention.RUNTIME)
        @Repeatable annotation class Mark(val id: Int)

        @Retention(AnnotationRetention.BINARY)
        annotation class NotAtRuntime

        @Mark(1) @Mark(2) @NotAtRuntime
    """ if "annotation" in p.features else ""
    targets = "@get:Mark(3) @set:Mark(4) @setparam:Mark(5) var cache: Int = 0" if annotations else ""
    s = Samples(f"""
        {annotations.strip()}
        open class Vault {{
            {p.visibility} fun guarded(i: Int) = step("guarded", {p.salt} + i)
            {internal}
            {delegate}
            {targets}
        }}
    """)
    s.both("access", """
        val fn = Vault::class.members.single { it.name == "guarded" }
        val prior = fn.isAccessible
        fn.isAccessible = true
        val result = fn.call(step("owner", Vault()), step("value", 3))
        val enabled = fn.isAccessible
        fn.isAccessible = false
        listOf(fn.visibility?.name, prior, result, enabled, fn.isAccessible)
    """)
    if p.visibility != "internal":
        # The Full-only exception wrapper is pinned separately in FullAccess.kt.
        s.lite["throws.denied"] = """
            val fn = Vault::class.java.asLite.members.single { it.name == "guarded" }
            val host = Vault()
            fn.isAccessible = true
            step("grant", fn.call(host, 1))
            fn.isAccessible = false
            fn.call(step("receiver", host), step("value", 2))
        """
    if internal:
        s.both("internal", """
            val fn = Vault::class.members.single { it.name == "twice" }
            listOf(fn.visibility?.name, fn.call(step("owner", Vault()), step("argument", 4)))
        """)
    if delegate:
        s.both("read-twice", """
            val fn = Vault::class.members.single { it.name == "cached" }
            val host = Vault()
            listOf(fn.call(step("receiver", host)), fn.call(step("receiver", host)))
        """)
        s.full["delegate"] = """
            val prop = Vault::class.memberProperties.single { it.name == "cached" }
            val host = Vault()
            prop.isAccessible = true
            val first = prop.getDelegate(step("host", host)) as Lazy<*>
            val result = listOf(first.isInitialized(), prop.get(host), first.isInitialized(),
                first === prop.getDelegate(host))
            prop.isAccessible = false
            result
        """
    if annotations:
        s.full["annotations"] = """
            val type = Vault::class
            val prop = type.memberProperties.single { it.name == "cache" } as KMutableProperty<*>
            listOf(type.findAnnotations<Mark>().map { it.id }, type.hasAnnotation<NotAtRuntime>(),
                prop.findAnnotation<Mark>()?.id, prop.getter.findAnnotation<Mark>()?.id,
                prop.setter.findAnnotation<Mark>()?.id, prop.setter.parameters.last().findAnnotation<Mark>()?.id)
        """
    return s


RENDER = {"hierarchy": hierarchy, "types": types, "outer": outer,
          "defaults": defaults, "suspend": suspending, "access": access}


FIXED = {
    "inner32": ("full", "Inner32.kt"),
    "fullAccess": ("full", "FullAccess.kt"),
    "liteBoundary": ("lite", "LiteBoundary.kt"),
}


@dataclass(frozen=True)
class Fixture:
    programs: tuple[Program, ...]
    fixed: tuple[str, ...] = ()
    focus: tuple[str, ...] = ()


def render(fixture: Fixture, out: Path):
    out.mkdir(parents=True, exist_ok=True)
    (out / "Trace.kt").write_bytes((HERE / "Trace.kt").read_bytes())
    for key in fixture.fixed:
        _, file = FIXED[key]
        (out / file).write_bytes((HERE / file).read_bytes())
    for program in fixture.programs:
        checks = RENDER[program.family](program)
        for surface in SURFACES:
            if fixture.focus and surface != fixture.focus[0]:
                if surface == "lite":
                    continue
                checks.full.clear()  # The Lite fixture still needs the model declarations.
            elif fixture.focus[:2] == (surface, program.key):
                name = fixture.focus[2]
                setattr(checks, surface, {name: getattr(checks, surface)[name]})
            source = checks.render(program.key, surface)
            (out / f"{surface.title()}{program.number}.kt").write_text(source)
    for surface in SURFACES:
        if fixture.focus and surface != fixture.focus[0]:
            continue
        calls = [f"    generated.{program.key}.{surface}()" for program in fixture.programs]
        for key in fixture.fixed:
            api, name = FIXED[key]
            if api == surface:
                calls.append(f"    {key}()")
            elif api == "lite" and surface == "full":
                # Also prove every exceptional Lite result against Full on the very same declarations.
                body = (out / name).read_text().split(f"fun {key}()", 1)[1]
                mirror = "package harness\n\nimport kotlin.reflect.full.primaryConstructor\n\nfun fullBoundary()"
                (out / "FullBoundary.kt").write_text(mirror + body.replace("::class.java.asLite", "::class"))
                calls.append("    fullBoundary()")
        if not calls:
            continue
        launcher = ["package harness", "", "fun main() {", *calls, "}", ""]
        (out / f"{surface.title()}.kt").write_text("\n".join(launcher))
