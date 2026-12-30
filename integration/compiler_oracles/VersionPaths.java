import java.io.*;
import java.util.*;
import java.util.zip.ZipFile;
import org.jetbrains.org.objectweb.asm.*;
import org.jetbrains.org.objectweb.asm.tree.*;

/** Offline CFG over the exact DevKit payloads. Never load plugin classes. */
public final class VersionPaths implements Opcodes {
    private static final String PREFIX = "META-INF/kotlin/plugin/io.heapy.reflekt/versions/";

    record Key(String owner, String name, String descriptor) {}
    record Call(Key target, AbstractInsnNode instruction) {}

    static Map<Key, Integer> constants(Map<Key, MethodNode> methods) {
        Map<Key, Integer> found = new HashMap<>();
        methods.forEach((key, m) -> {
            if ((m.access & ACC_STATIC) == 0 || !m.desc.equals("()Z") || !m.tryCatchBlocks.isEmpty()) return;
            var codes = new ArrayList<Integer>();
            for (var n : m.instructions) if (n.getOpcode() >= 0) codes.add(n.getOpcode());
            if (codes.size() == 2 && codes.get(1) == IRETURN &&
                    (codes.get(0) == ICONST_0 || codes.get(0) == ICONST_1))
                found.put(key, codes.get(0) - ICONST_0);
        });
        return found;
    }

    // Adjacency excludes labels, hence alternative predecessors with a different value on the stack.
    static Integer condition(JumpInsnNode jump, Map<Key, Integer> flags) {
        if ((jump.getOpcode() == IFEQ || jump.getOpcode() == IFNE) &&
                jump.getPrevious() instanceof MethodInsnNode call && call.getOpcode() == INVOKESTATIC)
            return flags.get(new Key(call.owner, call.name, call.desc));
        return null;
    }

    static Set<AbstractInsnNode> skipped(MethodNode m, Map<Key, Integer> flags) {
        if (flags.isEmpty() || m.instructions.size() == 0) return Set.of();
        for (var n : m.instructions) if (n.getOpcode() == JSR || n.getOpcode() == RET) return Set.of();
        var lost = unreachable(m, flags);
        // Exclude islands that were already dead before resolving the flags.
        if (!lost.isEmpty()) lost.removeAll(unreachable(m, Map.of()));
        return lost;
    }

    private static Set<AbstractInsnNode> unreachable(MethodNode m, Map<Key, Integer> flags) {
        var pending = new ArrayDeque<AbstractInsnNode>();
        pending.add(m.instructions.getFirst());
        for (var region : m.tryCatchBlocks) pending.add(region.handler);
        var unseen = new HashSet<>(Arrays.asList(m.instructions.toArray()));
        while (!pending.isEmpty()) {
            var n = pending.remove();
            if (!unseen.remove(n)) continue;
            int op = n.getOpcode();
            if (n instanceof JumpInsnNode jump) {
                Integer value = condition(jump, flags);
                boolean taken = value != null && (value == 0) == (op == IFEQ);
                if (value == null || taken) pending.add(jump.label);
                if (op == GOTO || taken) continue;
            } else if (n instanceof TableSwitchInsnNode table) {
                pending.add(table.dflt);
                pending.addAll(table.labels);
                continue;
            } else if (n instanceof LookupSwitchInsnNode lookup) {
                pending.add(lookup.dflt);
                pending.addAll(lookup.labels);
                continue;
            } else if (op == ATHROW || op >= IRETURN && op <= RETURN) continue;
            if (n.getNext() != null) pending.add(n.getNext());
        }
        return unseen;
    }

    private static void handles(Object value, Set<Key> roots, Set<String> literals) {
        if (value instanceof Handle h) roots.add(new Key(h.getOwner(), h.getName(), h.getDesc()));
        if (value instanceof Type type && type.getSort() == Type.OBJECT) literals.add(type.getInternalName());
        if (value instanceof ConstantDynamic dynamic) {
            handles(dynamic.getBootstrapMethod(), roots, literals);
            for (int i = 0; i < dynamic.getBootstrapMethodArgumentCount(); i++)
                handles(dynamic.getBootstrapMethodArgument(i), roots, literals);
        }
    }

    static final class Payload {
        final Map<Key, MethodNode> methods = new HashMap<>();
        final Map<Key, Set<AbstractInsnNode>> hidden = new HashMap<>();
        final Map<Key, List<Call>> calls = new HashMap<>();
        final Set<Key> targets = new HashSet<>(), instanceHelpers = new HashSet<>();
        final Set<Key> indirect = new HashSet<>(), gated = new HashSet<>(), helpers = new HashSet<>();
        final Set<String> literals = new HashSet<>(), guardedReceivers = new HashSet<>();
        final Set<Key> receiverPaths = new HashSet<>();

        void add(ClassNode owner) {
            boolean plain = "java/lang/Object".equals(owner.superName) && owner.interfaces.isEmpty();
            if ((owner.access & (ACC_PUBLIC | ACC_FINAL)) == ACC_FINAL && "java/lang/Object".equals(owner.superName)
                    && Collections.disjoint(owner.interfaces, Set.of("java/io/Serializable", "java/io/Externalizable")))
                guardedReceivers.add(owner.name);
            for (MethodNode m : owner.methods) {
                var key = new Key(owner.name, m.name, m.desc);
                if (methods.put(key, m) != null) throw new IllegalArgumentException("Duplicate method " + key);
                if ((owner.access & ACC_FINAL) != 0 && !m.name.startsWith("<")) {
                    if ((m.access & ACC_STATIC) != 0) helpers.add(key);
                    else if (plain && !Set.of("equals", "hashCode", "toString", "clone", "finalize").contains(m.name))
                        instanceHelpers.add(key);
                }
                for (var n : m.instructions) {
                    if (n instanceof MethodInsnNode call) {
                        var callee = new Key(call.owner, call.name, call.desc);
                        targets.add(callee);
                        calls.computeIfAbsent(key, k -> new ArrayList<>()).add(new Call(callee, n));
                    } else if (n instanceof InvokeDynamicInsnNode call) {
                        handles(call.bsm, indirect, literals);
                        for (var arg : call.bsmArgs) handles(arg, indirect, literals);
                    } else if (n instanceof LdcInsnNode ldc) handles(ldc.cst, indirect, literals);
                }
            }
        }

        void analyze(Map<Key, Integer> flags) {
            methods.forEach((key, m) -> hidden.put(key, skipped(m, flags)));
            helpers.removeAll(indirect);
            // External dispatch, handles and methods without direct users are possible entries.
            var entries = new HashSet<>(methods.keySet());
            entries.removeIf(k -> targets.contains(k) && !indirect.contains(k) &&
                    (helpers.contains(k) || instanceHelpers.contains(k)));
            // Subtract two walks so recursion cannot keep a guarded group open or turn an
            // isolated cycle into evidence of a version difference.
            var live = reachable(entries, true, Set.of());
            gated.addAll(reachable(entries, false, Set.of()));
            gated.removeAll(live);
            checkReceivers();
            var callbacks = new HashSet<Key>();
            methods.forEach((key, method) -> {
                if (guardedReceivers.contains(key.owner) && (method.access & ACC_STATIC) == 0
                        && !key.name.startsWith("<")) callbacks.add(key);
            });
            // Only propagate to helpers with no independent route to their bodies.
            if (!callbacks.isEmpty()) {
                receiverPaths.addAll(live);
                receiverPaths.removeAll(reachable(entries, true, callbacks));
            }
        }

        // A callback through an external interface still needs an instance. Keep the
        // call graph open and record this separate hint only for guarded construction.
        private void checkReceivers() {
            guardedReceivers.removeAll(literals);
            for (var key : indirect) if (key.name.equals("<init>")) guardedReceivers.remove(key.owner);
            var allocated = new HashSet<String>();
            var initialized = new HashSet<String>();
            methods.forEach((key, method) -> {
                for (var n : method.instructions) {
                    String owner;
                    if (n instanceof TypeInsnNode type && type.getOpcode() == NEW) {
                        owner = type.desc;
                        allocated.add(owner);
                    } else if (n instanceof MethodInsnNode call && call.name.equals("<init>")) {
                        owner = call.owner;
                        initialized.add(owner);
                    } else continue;
                    if (!gated.contains(key) && !hidden.get(key).contains(n)) guardedReceivers.remove(owner);
                }
            });
            guardedReceivers.retainAll(allocated);
            guardedReceivers.retainAll(initialized);
        }

        private Set<Key> reachable(Set<Key> entries, boolean resolveFlags, Set<Key> excluded) {
            var pending = new ArrayDeque<>(entries);
            var seen = new HashSet<Key>();
            while (!pending.isEmpty()) {
                var key = pending.remove();
                if (excluded.contains(key) || !seen.add(key)) continue;
                for (var call : calls.getOrDefault(key, List.of()))
                    if (methods.containsKey(call.target) && !(resolveFlags && hidden.get(key).contains(call.instruction)))
                        pending.add(call.target);
            }
            return seen;
        }

        String classify(Key key, int index, int opcode) {
            var n = methods.get(key).instructions.get(index);
            if (n.getOpcode() != opcode) throw new IllegalArgumentException("Mismatched instruction " + key);
            if (hidden.get(key).contains(n)) return "guarded";
            if (gated.contains(key)) return "guarded_callers";
            if (receiverPaths.contains(key)) return "guarded_receiver";
            if (helpers.contains(key) && !targets.contains(key)) return "no_direct_caller";
            return "open";
        }
    }

    public static void main(String[] args) throws Exception {
        Map<String, Payload> byVersion = new TreeMap<>();
        try (ZipFile jar = new ZipFile(args[0])) {
            for (var entry : Collections.list(jar.entries())) {
                String path = entry.getName();
                if (!path.startsWith(PREFIX) || !path.endsWith(".class")) continue;
                String version = path.substring(PREFIX.length()).split("/", 2)[0];
                var owner = new ClassNode();
                try (var bytes = jar.getInputStream(entry)) {
                    new ClassReader(bytes.readAllBytes()).accept(owner, 0);
                }
                byVersion.computeIfAbsent(version, v -> new Payload()).add(owner);
            }
        }
        if (byVersion.size() != 2) throw new IllegalArgumentException("Expected two payloads");
        var flags = new HashMap<String, Map<Key, Integer>>();
        byVersion.forEach((v, p) -> flags.put(v, constants(p.methods)));
        byVersion.forEach((v, p) -> {
            var different = new HashMap<>(flags.get(v));
            flags.forEach((w, map) -> {
                if (!v.equals(w)) different.entrySet().removeIf(e ->
                        !map.containsKey(e.getKey()) || map.get(e.getKey()).equals(e.getValue()));
            });
            different.forEach((key, value) ->
                System.out.println(String.join("\t", "flag", v, key.owner, key.name, value.toString())));
            p.analyze(different);
        });
        try (var request = new BufferedReader(new InputStreamReader(System.in, java.nio.charset.StandardCharsets.UTF_8))) {
            for (String line; (line = request.readLine()) != null;) {
                String[] row = line.split("\t");
                var key = new Key(row[1], row[2], row[3]);
                System.out.println(line + "\t" + byVersion.get(row[0]).classify(key,
                        Integer.parseInt(row[4]), Integer.parseInt(row[5])));
            }
        }
    }
}
