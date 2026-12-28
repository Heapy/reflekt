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
        Bytecode file = files.get(ROOT + caller);
        check(file != null, "Missing class " + caller);
        var required = Set.of(operations);
        var found = new HashSet<String>();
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
                if (!owner.equals(target) &&
                    !(owner.equals(file.type.name) && file.type.interfaces.contains(target))) continue;
                for (String op : required) {
                    if (call.name.equals(op) || call.name.equals(op + "$default")) {
                        found.add(op);
                        gates.add(call);
                    }
                }
            }
        }
        check(found.containsAll(required), caller + "." + method + " must call " + target + "." + required);
        if (caller.startsWith("invocation/") || caller.equals("access/CheckedProperty"))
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
        for (String type : List.of("invocation/GeneratedFunction", "invocation/InvocationView")) {
            requireCall(files, type, "callBy", invoker, "dispatchBy");
            requireCall(files, type, "dispatch", binder, "positional");
            requireCall(files, type, "dispatchBy", binder, "named");
        }
        String view = ROOT + "invocation/InvocationView";
        requireCall(files, "access/CheckedProperty", "call", view, "dispatch");
        requireCall(files, "access/CheckedProperty", "callBy", view, "dispatchPropertyBy");
        requireCall(files, "invocation/InvocationView", "dispatchPropertyBy", binder, "named");
        requireCall(files, "invocation/IndexedInvoker", "invokeSuspending", invoker, "dispatch");
        requireCall(files, "invocation/IndexedInvoker", "invokeSuspendingBy", invoker, "dispatchBy");
        requireCall(files, "lite/CallableAdapter", "call", "kotlin/reflect/KCallable", "call");
        requireCall(files, "lite/CallableAdapter", "call", ROOT + "lite/ArrayCall", "invoke");
        requireCall(files, "lite/ArrayCall", "invoke", "kotlin/reflect/KCallable", "call");
        requireCall(files, "lite/CallableAdapter", "callBy", invoker, "dispatchBy");
        String full = "runtime/CallableAdaptersKt";
        requireCall(files, "lite/LiteKt", "liteCallSuspend", ROOT + full, "indexedCallSuspend");
        requireCall(files, full, "indexedCallSuspend", invoker, "invokeSuspending");
        requireCall(files, full, "indexedCallSuspendBy", invoker, "invokeSuspendingBy");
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
