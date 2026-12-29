package architecture;

import java.util.*;
import java.util.function.Consumer;
import org.objectweb.asm.*;
import org.objectweb.asm.tree.*;
import static architecture.Bytecode.*;
import static org.objectweb.asm.Opcodes.*;

/** Run the same verifier on tiny class files and mutations of the real, successfully verified artifacts. */
final class ArchitectureFixtures {
    private interface Checked { void run() throws Exception; }

    private static void rejects(String reason, Checked mutant) throws Exception {
        try {
            mutant.run();
        } catch (IllegalStateException failure) {
            if (failure.getMessage().contains(reason)) return;
            throw failure;
        }
        throw new AssertionError("Architecture mutant survived: " + reason);
    }

    private static Bytecode fixture(String name, String dependency, Consumer<MethodVisitor> body) {
        return fixture(name, dependency, IR + "expressions/IrCall", body);
    }

    private static Bytecode fixture(String name, String dependency, String parameter, Consumer<MethodVisitor> body) {
        var writer = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        writer.visit(V17, ACC_FINAL | ACC_SYNTHETIC, name, null, "java/lang/Object", null);
        writer.visitField(ACC_PRIVATE, "types", "Ljava/util/List;", "Ljava/util/List<L" + dependency + ";>;", null).visitEnd();
        var method = writer.visitMethod(ACC_STATIC | ACC_SYNTHETIC, "probe$reflekt_core",
            "(L" + parameter + ";)V", null, null);
        method.visitCode();
        body.accept(method);
        method.visitInsn(RETURN);
        method.visitMaxs(0, 0);
        method.visitEnd();
        writer.visitEnd();
        return new Bytecode(writer.toByteArray());
    }

    private static void dependencies() throws Exception {
        String a = ROOT + "a/A", b = ROOT + "b/B";
        var first = fixture(a, b, m -> {});
        var second = fixture(b, "java/lang/String", m -> {
            m.visitLdcInsn(new Handle(H_INVOKESTATIC, a, "probe$reflekt_core", "(L" + IR + "expressions/IrCall;)V", false));
            m.visitInsn(POP);
        });
        rejects("Package cycle", () -> Boundaries.checkPackages("compiler", Map.of(a, first, b, second)));
        rejects("another Reflekt artifact", () -> Boundaries.checkPackages("compiler", Map.of(a, first)));
        rejects("links compiler API", () -> Boundaries.checkPackages("runtime", Map.of(a, fixture(a, IR + "IrElement", m -> {}))));
        rejects("Full outside", () -> Boundaries.checkPackages("compiler", Map.of(a, fixture(a, "kotlin/reflect/full/KClasses", m -> {}))));
        rejects("Lite outside", () -> Boundaries.checkPackages("compiler", Map.of(a, fixture(a, "kotlinx/reflect/lite/KClass", m -> {}))));
    }

    private enum Source { IR, ARRAY_LIST, MUTABLE_COPY, REVERSED_COPY }

    private static Bytecode collection(Source source, Consumer<MethodVisitor> write) {
        String irClass = IR + "declarations/IrClass";
        return fixture(PLUGIN + "analysis/Owner", "java/lang/String", irClass, m -> {
            if (source == Source.ARRAY_LIST) { m.visitTypeInsn(NEW, "java/util/ArrayList"); m.visitInsn(DUP); }
            m.visitVarInsn(ALOAD, 0);
            m.visitMethodInsn(INVOKEVIRTUAL, irClass, "getDeclarations", "()Ljava/util/List;", false);
            switch (source) {
                case IR -> {}
                case ARRAY_LIST -> m.visitMethodInsn(INVOKESPECIAL, "java/util/ArrayList", "<init>", "(Ljava/util/Collection;)V", false);
                case MUTABLE_COPY -> m.visitMethodInsn(INVOKESTATIC, "kotlin/collections/CollectionsKt", "toMutableList",
                    "(Ljava/util/Collection;)Ljava/util/List;", false);
                case REVERSED_COPY -> m.visitMethodInsn(INVOKESTATIC, "kotlin/collections/CollectionsKt", "reversed",
                    "(Ljava/lang/Iterable;)Ljava/util/List;", false);
            }
            m.visitVarInsn(ASTORE, 1);
            m.visitVarInsn(ALOAD, 1);
            m.visitTypeInsn(CHECKCAST, "java/util/List");
            write.accept(m);
        });
    }

    private static void checkWrite(Consumer<MethodVisitor> write) throws Exception {
        for (var source : Source.values()) {
            var probe = collection(source, write);
            if (source == Source.IR) rejects("mutates an IR collection", () -> CompilerStages.verify(probe));
            else CompilerStages.verify(probe);
        }
    }

    private static void collectionWrites() throws Exception {
        for (String op : List.of("clear", "addFirst", "addLast", "removeFirst", "removeLast")) {
            checkWrite(m -> {
                boolean add = op.startsWith("add");
                boolean remove = op.startsWith("remove");
                if (add) m.visitInsn(ACONST_NULL);
                String desc = add ? "(Ljava/lang/Object;)V" : remove ? "()Ljava/lang/Object;" : "()V";
                m.visitMethodInsn(INVOKEINTERFACE, "java/util/List", op, desc, true);
                if (remove) m.visitInsn(POP);
            });
        }
        for (String op : List.of("removeFirst", "removeLast", "removeFirstOrNull", "removeLastOrNull")) {
            checkWrite(m -> {
                m.visitMethodInsn(INVOKESTATIC, "kotlin/collections/CollectionsKt", op, "(Ljava/util/List;)Ljava/lang/Object;", false);
                m.visitInsn(POP);
            });
        }
        for (String op : List.of("rotate", "shuffle", "copy")) {
            checkWrite(m -> {
                if (op.equals("rotate")) m.visitInsn(ICONST_1);
                if (op.equals("copy")) m.visitVarInsn(ALOAD, 1);
                String arg = op.equals("rotate") ? "I" : op.equals("copy") ? "Ljava/util/List;" : "";
                m.visitMethodInsn(INVOKESTATIC, "java/util/Collections", op, "(Ljava/util/List;" + arg + ")V", false);
            });
        }
        for (String op : List.of("asReversed", "asReversedMutable", "reversed", "synchronizedList", "checkedList")) {
            checkWrite(m -> {
                if (op.equals("reversed")) m.visitMethodInsn(INVOKEINTERFACE, "java/util/List", op, "()Ljava/util/List;", true);
                else {
                    if (op.equals("checkedList")) m.visitLdcInsn(Type.getType(Object.class));
                    String arg = op.equals("checkedList") ? "Ljava/lang/Class;" : "";
                    String owner = op.startsWith("as") ? "kotlin/collections/CollectionsKt" : "java/util/Collections";
                    m.visitMethodInsn(INVOKESTATIC, owner, op, "(Ljava/util/List;" + arg + ")Ljava/util/List;", false);
                }
                m.visitMethodInsn(INVOKEINTERFACE, "java/util/List", "clear", "()V", true);
            });
        }
    }

    static void stages(Map<String, Bytecode> compiler) throws Exception {
        collectionWrites();
        rejects("mutates IR through", () -> CompilerStages.verify(fixture(PLUGIN + "analysis/Owner", "java/lang/String", m -> {
            m.visitVarInsn(ALOAD, 0);
            m.visitInsn(ACONST_NULL);
            m.visitMethodInsn(INVOKEVIRTUAL, IR + "expressions/IrCall", "setType", "(L" + IR + "types/IrType;)V", false);
        })));
        rejects("emit IR", () -> CompilerStages.verify(fixture(PLUGIN + "recognition/Owner", IR + "builders/IrBuilder", m -> {})));
        rejects("operation eligibility", () -> CompilerStages.verify(fixture(PLUGIN + "optimization/Owner",
            PLUGIN + "resolution/ResolvedCall", m -> {})));
        rejects("repeats analysis", () -> CompilerStages.verify(fixture(PLUGIN + "diagnostics/Owner",
            PLUGIN + "resolution/ReflectionResolver", m -> {})));
        for (String method : List.of("emit", "fuse", "visitCall")) {
            decisionMutation(compiler, method, "record", "Diverging resolution", ArchitectureFixtures::substituteNull);
            decisionMutation(compiler, method, "record", "before coverage", call -> {
                // Both paths retain the original arguments, but one skips the report.
                var report = new LabelNode();
                var done = new LabelNode();
                var branch = new InsnList();
                branch.add(new VarInsnNode(ALOAD, 1));
                branch.add(new MethodInsnNode(INVOKEVIRTUAL, IR + "expressions/IrCall", "getStartOffset", "()I", false));
                branch.add(new InsnNode(ICONST_1));
                branch.add(new InsnNode(IAND));
                branch.add(new JumpInsnNode(IFNE, report));
                branch.add(new InsnNode(POP2));
                branch.add(new InsnNode(POP2));
                branch.add(new JumpInsnNode(GOTO, done));
                branch.add(report);
                call.body.instructions.insertBefore(call.insn, branch);
                call.body.instructions.insert(call.insn, done);
                call.body.maxStack += 2;
            });
            decisionMutation(compiler, method, "record", "Missing coverage", call -> {
                // Remove record while keeping receiver and argument evaluation intact.
                call.insert(POP2);
                call.insert(POP2);
                call.body.instructions.remove(call.insn);
            });
        }
        for (String method : List.of("visitCall", "fuse"))
            decisionMutation(compiler, method, "emit", "Unreported replacement", ArchitectureFixtures::substituteNull);
        decisionMutation(compiler, "emit", "getDecision", "Diverging resolution", ArchitectureFixtures::substituteNull);
        decisionMutation(compiler, "emit", "getExpression", "Diverging resolution", ArchitectureFixtures::substituteNull);
        decisionMutation(compiler, "emit", "getExpression", "Diverging resolution", call -> {
            var replace = new InsnList();
            replace.add(new InsnNode(POP));
            replace.add(new InsnNode(ACONST_NULL));
            call.body.instructions.insert(call.insn, replace);
        });
    }

    private record Site(MethodNode body, MethodInsnNode insn) {
        void insert(int opcode) { body.instructions.insertBefore(insn, new InsnNode(opcode)); }
    }

    private static void substituteNull(Site call) {
        call.insert(POP);
        call.insert(ACONST_NULL);
    }

    private static void decisionMutation(Map<String, Bytecode> compiler, String method, String target,
                                         String reason, Consumer<Site> edit) throws Exception {
        var lowering = copy(compiler, "plugin/ReflectionLowering");
        for (var body : lowering.methods) if (body.name.equals(method)) {
            for (var insn : body.instructions) if (insn instanceof MethodInsnNode call && call.name.equals(target)) {
                edit.accept(new Site(body, call));
                rejects(reason, () -> CompilerStages.checkDecisions(lowering));
                return;
            }
        }
        throw new AssertionError("Missing " + method + "." + target);
    }

    private static ClassNode copy(Map<String, Bytecode> files, String name) {
        var node = new ClassNode();
        files.get(ROOT + name).type.accept(node);
        return node;
    }

    private static Map<String, Bytecode> mutate(Map<String, Bytecode> files, String name, Consumer<ClassNode> edit) {
        var copy = new TreeMap<>(files);
        var node = copy(files, name);
        edit.accept(node);
        var writer = new ClassWriter(0);
        node.accept(writer);
        copy.put(node.name, new Bytecode(writer.toByteArray()));
        return copy;
    }

    private static void generatedLinks(Map<String, Bytecode> runtime) throws Exception {
        String provider = "demo/ReflektIndex_fixture";
        String pair = ROOT + "invocation/PairInvoker";
        String arguments = "(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;";
        String factory = "(Ljava/lang/invoke/MethodHandles$Lookup;Ljava/lang/String;Ljava/lang/invoke/MethodType;" +
            "Ljava/lang/invoke/MethodType;Ljava/lang/invoke/MethodHandle;Ljava/lang/invoke/MethodType;)Ljava/lang/invoke/CallSite;";
        var bootstrap = new Handle(H_INVOKESTATIC, "java/lang/invoke/LambdaMetafactory", "metafactory", factory, false);
        var target = new Handle(H_INVOKESTATIC, provider, "apply", arguments, false);
        var query = fixture("demo/Query", "java/lang/Object", method -> {
            method.visitFieldInsn(GETSTATIC, ROOT + "Reflekt", "INSTANCE", "L" + ROOT + "Reflekt;");
            method.visitInsn(POP);
        });
        var surface = IndexAbi.surface(runtime);
        for (String link : List.of("SAM", "handle", "array")) {
            var code = fixture(provider, "java/lang/Object", method -> {
                String builder = ROOT + "metadata/MetadataBuilder";
                method.visitTypeInsn(NEW, builder);
                method.visitMethodInsn(INVOKESPECIAL, builder, "<init>", "()V", false);
                switch (link) {
                    case "SAM" -> method.visitInvokeDynamicInsn("invokePair", "()L" + pair + ";", bootstrap,
                        Type.getMethodType(arguments), target, Type.getMethodType(arguments));
                    case "handle" -> method.visitLdcInsn(new Handle(H_INVOKEINTERFACE, pair, "invokePair", arguments, true));
                    case "array" -> method.visitLdcInsn(Type.getType("[[L" + pair + ";"));
                }
                method.visitInsn(POP);
            });
            var files = Map.of(provider, code, query.type.name, query);
            GeneratedLinks.checkModule(surface, files);
            var missing = new TreeSet<>(surface);
            String prefix = link.equals("array") ? "class invocation/PairInvoker " : "invocation/PairInvoker.invokePair(";
            check(missing.removeIf(line -> line.startsWith(prefix)), "No ABI entry for " + link);
            rejects("Unrecorded generated ABI", () -> GeneratedLinks.checkModule(missing, files));
        }
    }

    private static void partialBinderBypass(Map<String, Bytecode> runtime) throws Exception {
        // Keep the normal binder call intact on the other branch. Even an ignored return
        // value is dangerous when the target has observable effects.
        for (boolean rawCall : List.of(true, false)) {
            var bypass = mutate(runtime, "invocation/GeneratedFunction", node -> {
                var method = node.methods.stream().filter(m -> m.name.equals("call")).findFirst().orElseThrow();
                var raw = node.methods.stream().filter(m -> m.name.startsWith("invoke$")).findFirst().orElseThrow();
                var normal = new LabelNode();
                var branch = new InsnList();
                branch.add(new VarInsnNode(ALOAD, 1));
                branch.add(new InsnNode(ARRAYLENGTH));
                branch.add(new InsnNode(ICONST_4));
                branch.add(new JumpInsnNode(IF_ICMPNE, normal));
                if (rawCall) {
                    branch.add(new VarInsnNode(ALOAD, 0));
                    branch.add(new VarInsnNode(ALOAD, 1));
                    branch.add(new VarInsnNode(ALOAD, 1));
                    branch.add(new MethodInsnNode(INVOKEVIRTUAL, node.name, raw.name, raw.desc, false));
                    branch.add(new InsnNode(POP));
                } else {
                    branch.add(new InsnNode(ACONST_NULL));
                    branch.add(new InsnNode(ARETURN));
                }
                branch.add(normal);
                method.instructions.insert(branch);
                method.maxStack = Math.max(method.maxStack, 3);
            });
            rejects("before binding", () -> Boundaries.invocation(bypass));
        }
    }

    private static void partialAdapterBypass(Map<String, Bytecode> runtime) throws Exception {
        record Entry(String adapter, String name) {}
        for (var entry : List.of(
                new Entry("lite/CallableAdapter", "call"),
                new Entry("lite/CallableAdapter", "callBy"),
                new Entry("lite/CallableAdapter", "callExternal"),
                new Entry("lite/ArrayCall", "invoke"),
                new Entry("lite/LiteKt", "liteCallSuspend"),
                new Entry("runtime/CallableAdaptersKt", "indexedCallSuspend"),
                new Entry("runtime/CallableAdaptersKt", "unitResult"),
                new Entry("runtime/CallableAdaptersKt", "indexedCallSuspendBy"))) {
            var bypass = mutate(runtime, entry.adapter(), node -> {
                var method = node.methods.stream().filter(m -> m.name.equals(entry.name())).findFirst().orElseThrow();
                var normal = new LabelNode();
                var branch = new InsnList();
                branch.add(new VarInsnNode(ALOAD, (method.access & ACC_STATIC) == 0 ? 1 : 0));
                branch.add(new JumpInsnNode(IFNONNULL, normal));
                branch.add(new InsnNode(ACONST_NULL));
                branch.add(new InsnNode(ARETURN));
                branch.add(normal);
                method.instructions.insert(branch);
            });
            rejects("before binding", () -> Boundaries.invocation(bypass));
        }
    }

    private static void suspendUnitBypass(Map<String, Bytecode> runtime) throws Exception {
        for (String change : List.of("swallow", "replace", "omit")) {
            var broken = mutate(runtime, "runtime/CallableAdaptersKt", node -> {
                var body = node.methods.stream().filter(m -> m.name.equals("unitResult")).findFirst().orElseThrow();
                int checks = 0;
                for (var insn : body.instructions) {
                    if (!(insn instanceof MethodInsnNode call) || !call.name.equals("throwOnFailure") || ++checks != 2) continue;
                    if (change.equals("omit")) {
                        call.name = "bypass";
                    } else if (change.equals("replace")) {
                        for (var result : body.instructions) {
                            if (result instanceof FieldInsnNode field && field.owner.equals("kotlin/Unit"))
                                body.instructions.set(result, new InsnNode(ACONST_NULL));
                        }
                    } else {
                        var start = new LabelNode();
                        var end = new LabelNode();
                        var handler = new LabelNode();
                        body.instructions.insertBefore(call, start);
                        body.instructions.insert(call, end);
                        body.instructions.add(handler);
                        body.instructions.add(new InsnNode(POP));
                        body.instructions.add(new InsnNode(ACONST_NULL));
                        body.instructions.add(new InsnNode(ARETURN));
                        body.tryCatchBlocks.add(new TryCatchBlockNode(start, end, handler, "java/lang/Throwable"));
                    }
                    return;
                }
                throw new AssertionError("Missing resumed failure");
            });
            rejects("before binding", () -> Boundaries.invocation(broken));
        }
        for (int state = 0; state < 3; state++) {
            int target = state;
            var bypass = mutate(runtime, "runtime/CallableAdaptersKt", node -> {
                var body = node.methods.stream().filter(m -> m.name.equals("unitResult")).findFirst().orElseThrow();
                for (var insn : body.instructions) {
                    if (!(insn instanceof TableSwitchInsnNode resume)) continue;
                    var wrong = new LabelNode();
                    resume.labels.set(target, wrong);
                    body.instructions.add(wrong);
                    body.instructions.add(new InsnNode(ACONST_NULL));
                    body.instructions.add(new InsnNode(ARETURN));
                    return;
                }
                throw new AssertionError("Missing Unit continuation");
            });
            rejects("before binding", () -> Boundaries.invocation(bypass));
        }
    }

    private static void directBodyAccess(Map<String, Bytecode> runtime) throws Exception {
        String owner = ROOT + "invocation/GeneratedFunction";
        var internal = runtime.get(owner).type.methods.stream().filter(m -> m.name.startsWith("invoke$")).findFirst().orElseThrow();
        for (boolean field : List.of(true, false)) {
            var bypass = new TreeMap<>(runtime);
            var adapter = fixture(ROOT + "lite/DirectBody", "java/lang/Object", method -> {
                method.visitInsn(ACONST_NULL);
                if (field) {
                    method.visitFieldInsn(GETFIELD, owner, "body", "Lkotlin/jvm/functions/Function1;");
                } else {
                    method.visitInsn(ACONST_NULL);
                    method.visitInsn(ACONST_NULL);
                    method.visitMethodInsn(INVOKEVIRTUAL, owner, internal.name, internal.desc, false);
                }
                method.visitInsn(POP);
            });
            bypass.put(adapter.type.name, adapter);
            rejects("Invocation internals escaped core", () -> Boundaries.invocation(bypass));
        }
    }

    static void verify(Map<String, Bytecode> runtime) throws Exception {
        dependencies();
        record Edge(String owner, String method, String target) {}
        for (var edge : List.of(
                new Edge("lite/CallableAdapter", "callBy", "dispatchBy"),
                new Edge("invocation/InvocationView", "dispatchBy", "named"),
                new Edge("invocation/InvocationView", "dispatchPropertyBy", "named"),
                new Edge("access/CheckedProperty", "call", "dispatch"),
                new Edge("access/CheckedProperty", "callBy", "dispatchPropertyBy"),
                new Edge("access/Accessor", "call", "call"),
                new Edge("access/Accessor", "callBy", "dispatchBy"),
                new Edge("invocation/IndexedInvoker", "invokeSuspending", "dispatch"),
                new Edge("runtime/CallableAdaptersKt", "indexedCallSuspendBy", "invokeSuspendingBy"),
                new Edge("runtime/CallableAdaptersKt", "indexedCallSuspend", "unitResult"),
                new Edge("runtime/CallableAdaptersKt", "indexedCallSuspendBy", "unitResult"),
                new Edge("runtime/CallableAdaptersKt", "unitResult", "invokeSuspending"),
                new Edge("runtime/CallableAdaptersKt", "unitResult", "invokeSuspendingBy"),
                new Edge("lite/CallableAdapter", "call", "invoke"),
                new Edge("lite/ArrayCall", "invoke", "call"),
                new Edge("invocation/GeneratedFunction", "call", "unboundArguments"),
                new Edge("invocation/InvocationView", "dispatch", "positional"),
                new Edge("invocation/InvocationView", "callBy", "dispatchBy"),
                new Edge("invocation/ArgumentBinderKt", "unboundArguments", "positional"),
                new Edge("invocation/ArgumentBinderKt", "named", "bindNamed"),
                new Edge("invocation/ArgumentBinderKt", "positional", "checkArity"),
                new Edge("invocation/ArgumentBinderKt", "unboundArguments", "checkArity"))) {
            var bypass = mutate(runtime, edge.owner(), node -> {
                for (var method : node.methods) {
                    if (!method.name.equals(edge.method()) && !method.name.equals(edge.method() + "$suspendImpl")) continue;
                    for (var insn : method.instructions) {
                        if (insn instanceof MethodInsnNode call && (call.name.equals(edge.target()) ||
                            call.name.equals(edge.target() + "$default"))) call.name = "bypass";
                    }
                }
            });
            rejects("must call", () -> Boundaries.invocation(bypass));
        }
        var openBinder = mutate(runtime, "invocation/InvocationView", n ->
            n.methods.stream().filter(m -> m.name.equals("dispatchBy")).forEach(m -> m.access &= ~ACC_FINAL));
        rejects("Overridable binder", () -> Boundaries.invocation(openBinder));
        for (var type : List.of("invocation/GeneratedFunction", "invocation/BoundFunction", "access/CheckedFunction")) {
            var detached = mutate(runtime, type, n -> n.superName = "java/lang/Object");
            rejects("must inherit the shared binder", () -> Boundaries.invocation(detached));
        }
        for (var type : List.of("invocation/BoundFunction", "access/CheckedFunction")) {
            var bypass = mutate(runtime, type, n -> {
                var m = n.visitMethod(ACC_PUBLIC | ACC_VARARGS, "call", "([Ljava/lang/Object;)Ljava/lang/Object;", null, null);
                m.visitCode();
                m.visitInsn(ACONST_NULL);
                m.visitInsn(ARETURN);
                m.visitMaxs(1, 2);
                m.visitEnd();
            });
            rejects("must inherit the shared binder", () -> Boundaries.invocation(bypass));
        }
        generatedLinks(runtime);
        directBodyAccess(runtime);
        partialBinderBypass(runtime);
        partialAdapterBypass(runtime);
        suspendUnitBypass(runtime);
        var format = IndexAbi.version(runtime);
        String signature = IndexAbi.fingerprint(IndexAbi.surface(runtime));
        String first = format + "\tbaseline\t" + signature + "\ttest";
        String addition = "\tcompatible\t" + "0".repeat(64) + "\tAdd optional bridge";
        IndexAbi.decision(List.of(first, format + addition), format, "0".repeat(64));
        rejects("Invalid index", () -> IndexAbi.decision(List.of(first, (format + 1) + addition), format + 1, "0".repeat(64)));
        var mask = mutate(runtime, "model/FlagsKt", n -> n.fields.stream()
            .filter(f -> f.name.equals("FUNCTION_PRIVATE")).findFirst().orElseThrow().value = 0);
        var registration = mutate(runtime, "metadata/MetadataBuilder", n -> n.methods.removeIf(m -> m.name.equals("add")));
        var fallback = mutate(runtime, "platform/PlatformFallback",
            n -> n.methods.removeIf(m -> m.name.equals("annotationDefault")));
        var parent = mutate(runtime, "types/TypeSubstitutionKt",
            n -> n.methods.removeIf(m -> m.name.equals("linkedSuperclasses")));
        for (var mutant : List.of(mask, registration, fallback, parent)) {
            String changed = IndexAbi.fingerprint(IndexAbi.surface(mutant));
            rejects("Generated ABI changed", () -> IndexAbi.decision(List.of(first), format, changed));
            String breaking = "\tbreaking\t" + changed + "\tChanged provider";
            rejects("Invalid index", () -> IndexAbi.decision(List.of(first, format + breaking), format, changed));
            IndexAbi.decision(List.of(first, (format + 1) + breaking), format + 1, changed);
        }
        String packageName = "demo/ReflektIndex_fixture";
        var stale = fixture(packageName, "java/lang/Object", method ->
            method.visitMethodInsn(INVOKESTATIC, ROOT + "types/TypeSubstitutionKt", "linkedSuperclasses", "()V", false));
        rejects("Unrecorded generated ABI", () -> GeneratedLinks.checkModule(IndexAbi.surface(runtime),
            Map.of(packageName, stale)));
        System.out.println("Verified negative architecture fixtures");
    }
}
