package architecture;

import java.util.*;
import org.objectweb.asm.tree.*;
import static architecture.Bytecode.*;

final class Boundaries {
    static void checkPackages(String module, Map<String, Bytecode> classes) {
        var graph = new TreeMap<String, Set<String>>();
        for (var file : classes.values()) {
            String name = file.type.name;
            String source = pkg(name);
            var edges = graph.computeIfAbsent(source, key -> new TreeSet<>());
            for (var ref : file.references) {
                if (ref.startsWith("kotlinx/reflect/lite/"))
                    check(name.startsWith(ROOT + "lite/"), "Lite outside its adapter: " + name + " -> " + ref);
                if (ref.startsWith("kotlin/reflect/full/") || ref.startsWith("kotlin/reflect/jvm/"))
                    check(name.startsWith(ROOT + "fallback/"), "Full outside fallback: " + name + " -> " + ref);
                if (ref.startsWith(ROOT)) {
                    check(classes.containsKey(ref), module + " links another Reflekt artifact: " + name + " -> " + ref);
                    if (!source.equals(pkg(ref))) edges.add(pkg(ref));
                }
                if (!module.equals("compiler") &&
                    (ref.startsWith("org/jetbrains/kotlin/") || ref.startsWith("com/intellij/"))) {
                    boolean buildApi = module.equals("gradle-plugin") &&
                        (ref.startsWith("org/jetbrains/kotlin/gradle/") ||
                         ref.startsWith("org/jetbrains/kotlin/compiler/plugin/devkit/"));
                    check(buildApi, module + " links compiler API: " + name + " -> " + ref);
                }
            }
        }
        var done = new HashSet<String>();
        for (String root : graph.keySet()) visit(root, graph, new ArrayList<>(), done);
        System.out.println(module + " packages " + graph.size() + ", classes " + classes.size());
    }

    private static String pkg(String type) { return type.substring(0, type.lastIndexOf('/') + 1); }

    private static void visit(String current, Map<String, Set<String>> graph, List<String> path, Set<String> done) {
        if (done.contains(current)) return;
        int cycle = path.indexOf(current);
        if (cycle >= 0) throw new IllegalStateException("Package cycle " +
            String.join(" -> ", path.subList(cycle, path.size())) + " -> " + current);
        path.add(current);
        for (String next : graph.get(current)) visit(next, graph, path, done);
        path.remove(path.size() - 1);
        done.add(current);
    }

    static void requireCall(
        Map<String, Bytecode> files, String caller, String method, String target, String... operations
    ) {
        requireRoutes(files, caller, method, Arrays.stream(operations)
            .map(name -> new Target(target, name)).toList());
    }

    private record Target(String owner, String name) {}

    // Every declared route must exist. On each successful path an adapter must use one of
    // them, including the branch that hands an external mirror back to its own implementation.
    private static void requireRoutes(
        Map<String, Bytecode> files, String caller, String method, List<Target> required
    ) {
        Bytecode file = files.get(ROOT + caller);
        check(file != null, "Missing class " + caller);
        var found = new HashSet<Target>();
        var paths = new LinkedHashMap<MethodNode, Set<AbstractInsnNode>>();
        for (var body : file.type.methods) {
            if (!body.name.equals(method) && !body.name.equals(method + "$suspendImpl")) continue;
            var gates = new HashSet<AbstractInsnNode>();
            paths.put(body, gates);
            for (var insn : body.instructions) {
                if (!(insn instanceof MethodInsnNode call)) continue;
                // javac can name a subclass (CheckedFunction) for a method declared by InvocationView.
                var owner = call.owner;
                for (var callee = files.get(owner); callee != null; callee = files.get(owner)) {
                    if (callee.type.methods.stream().anyMatch(m -> m.name.equals(call.name) && m.desc.equals(call.desc))) break;
                    owner = callee.type.superName;
                }
                if (call.owner.equals(file.type.name) && call.name.equals(method + "$suspendImpl")) {
                    gates.add(call);
                    continue;
                }
                for (var route : required) {
                    if (!owner.equals(route.owner()) &&
                        !(owner.equals(file.type.name) && file.type.interfaces.contains(route.owner()))) continue;
                    if (call.name.equals(route.name()) || call.name.equals(route.name() + "$default")) {
                        found.add(route);
                        gates.add(call);
                    }
                }
            }
        }
        check(found.containsAll(required), caller + "." + method + " must call " + required);
        if (!caller.startsWith("plugin/"))
            paths.forEach((body, gates) -> BindingPaths.verify(file.type.name, body, gates));
    }

    static void invocation(Map<String, Bytecode> files) {
        String invoker = ROOT + "invocation/IndexedInvoker";
        String binder = ROOT + "invocation/ArgumentBinderKt";
        requireCall(files, "invocation/GeneratedFunction", "call", binder, "unboundArguments");
        requireCall(files, "invocation/InvocationView", "call", invoker, "dispatch");
        requireCall(files, "invocation/ArgumentBinderKt", "unboundArguments", binder, "positional", "checkArity");
        requireCall(files, "invocation/ArgumentBinderKt", "positional", binder, "checkArity");
        requireCall(files, "invocation/ArgumentBinderKt", "named", binder, "bindNamed");
        String view = ROOT + "invocation/InvocationView";
        requireCall(files, "invocation/InvocationView", "callBy", invoker, "dispatchBy");
        requireCall(files, "invocation/InvocationView", "dispatch", binder, "positional");
        requireCall(files, "invocation/InvocationView", "dispatchBy", binder, "named");
        var common = Set.of("callBy", "dispatch", "dispatchBy", "dispatchPropertyBy");
        for (var method : files.get(view).type.methods) {
            if (common.contains(method.name))
                check((method.access & org.objectweb.asm.Opcodes.ACC_FINAL) != 0, "Overridable binder " + method.name);
        }
        for (var type : List.of("invocation/GeneratedFunction", "invocation/BoundFunction", "access/CheckedFunction")) {
            var child = files.get(ROOT + type);
            check(child != null && view.equals(child.type.superName) && child.type.methods.stream().noneMatch(m ->
                common.contains(m.name) || m.name.equals("call") && !type.equals("invocation/GeneratedFunction")),
                type + " must inherit the shared binder");
        }
        requireCall(files, "access/CheckedProperty", "call", view, "dispatch");
        requireCall(files, "access/CheckedProperty", "callBy", view, "dispatchPropertyBy");
        requireCall(files, "access/Accessor", "call", "kotlin/reflect/KFunction", "call");
        requireCall(files, "access/Accessor", "callBy", invoker, "dispatchBy");
        requireCall(files, "invocation/InvocationView", "dispatchPropertyBy", binder, "named");
        requireCall(files, "invocation/IndexedInvoker", "invokeSuspending", invoker, "dispatch");
        requireCall(files, "invocation/IndexedInvoker", "invokeSuspendingBy", invoker, "dispatchBy");
        String callable = "kotlin/reflect/KCallable";
        String adapter = "lite/CallableAdapter";
        requireRoutes(files, adapter, "call", List.of(
            new Target(callable, "call"), new Target(ROOT + "lite/ArrayCall", "invoke")));
        requireCall(files, "lite/ArrayCall", "invoke", callable, "call");
        requireRoutes(files, adapter, "callBy", List.of(
            new Target(invoker, "dispatchBy"), new Target(ROOT + adapter, "callExternal")));
        requireCall(files, adapter, "callExternal", callable, "callBy");
        String full = "runtime/CallableAdaptersKt";
        requireRoutes(files, "lite/LiteKt", "liteCallSuspend", List.of(
            new Target(ROOT + full, "indexedCallSuspend"), new Target("kotlinx/reflect/lite/full/KCallables", "callSuspend")));
        for (String suffix : List.of("", "By")) {
            requireRoutes(files, full, "indexedCallSuspend" + suffix, List.of(
                new Target(invoker, "invokeSuspending" + suffix),
                new Target(ROOT + full, "unitResult"),
                new Target(callable, "call" + suffix),
                new Target(ROOT + "platform/PlatformFallback", "callSuspend" + suffix)));
        }
        requireCall(files, full, "unitResult", invoker, "invokeSuspending", "invokeSuspendingBy");
        for (var file : files.values()) {
            if (file.type.name.startsWith(ROOT + "invocation/")) continue;
            String function = ROOT + "invocation/GeneratedFunction";
            for (var field : file.fields) {
                // Inheritance copies the body while rebuilding metadata. Only invocation may execute it.
                if (field.owner().equals(function) && field.name().equals("body"))
                    check(file.type.name.startsWith(ROOT + "metadata/"),
                        "Invocation internals escaped core: " + file.type.name + " -> " + field);
            }
            for (var call : file.calls) {
                if (call.owner().equals(function))
                    check(!call.name().equals("invoke") && !call.name().startsWith("invoke$"),
                        "Invocation internals escaped core: " + file.type.name + " -> " + call);
                if (!call.owner().equals(binder)) continue;
                check(!Set.of("positional", "unboundArguments", "checkArity", "named", "bindNamed", "getOmittedArgument").contains(call.name()),
                    "Invocation internals escaped core: " + file.type.name + " -> " + call);
            }
        }
    }
}
