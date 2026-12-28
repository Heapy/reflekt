package architecture;

import java.nio.file.*;
import java.util.*;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.InvokeDynamicInsnNode;
import static architecture.Bytecode.*;

/** Compare the actual operations consumer and its generated providers with the producer's reviewed surface. */
public final class GeneratedLinks {
    private static Set<String> definitions(Collection<String> surface) {
        Set<String> result = new HashSet<>();
        for (String line : surface) {
            String[] parts = line.split(" ", 4);
            if (line.startsWith("class ")) {
                result.add("class " + parts[1]);
                continue;
            }
            if (parts.length >= 3) result.add(parts[0].contains("(") ? parts[0] : parts[0] + ":" + parts[2]);
        }
        return result;
    }

    private static void collect(Set<String> links, Collection<Member> calls, String separator) {
        for (var call : calls) {
            if (call.owner().startsWith(ROOT))
                links.add(call.owner().substring(ROOT.length()) + "." + call.name() + separator + call.descriptor());
        }
    }

    // Remapping sees the bootstrap and implementation handles. The SAM name belongs to
    // the invokedynamic site, and its erased descriptor is the first metafactory argument.
    private static void collectSam(Set<String> links, Bytecode code) {
        for (var method : code.type.methods) {
            for (var insn : method.instructions) {
                if (!(insn instanceof InvokeDynamicInsnNode site) ||
                    !site.bsm.getOwner().equals("java/lang/invoke/LambdaMetafactory")) continue;
                Type owner = Type.getReturnType(site.desc);
                if (owner.getSort() != Type.OBJECT || !owner.getInternalName().startsWith(ROOT)) continue;
                check(site.bsmArgs.length > 0 && site.bsmArgs[0] instanceof Type type && type.getSort() == Type.METHOD,
                    "Missing SAM descriptor for " + site.name + site.desc);
                links.add(owner.getInternalName().substring(ROOT.length()) + "." + site.name + site.bsmArgs[0]);
            }
        }
    }

    static void checkModule(Collection<String> surface, Map<String, Bytecode> classes) {
        var definitions = definitions(surface);
        var providers = new TreeSet<String>();
        var queries = new TreeSet<String>();
        var types = new TreeSet<String>();
        for (var entry : classes.entrySet()) {
            var name = entry.getKey();
            var links = name.contains("/ReflektIndex_") || name.contains("/ReflektDirectory_") ? providers : queries;
            collect(links, entry.getValue().calls, "");
            collect(links, entry.getValue().fields, ":");
            collectSam(links, entry.getValue());
            for (String reference : entry.getValue().references) {
                if (reference.startsWith(ROOT)) types.add("class " + reference.substring(ROOT.length()));
            }
        }
        var missing = new TreeSet<>(providers);
        missing.addAll(queries);
        missing.addAll(types);
        missing.removeAll(definitions);
        check(missing.isEmpty(), "Unrecorded generated ABI links\n" + String.join("\n", missing));
        check(!providers.isEmpty() && !queries.isEmpty(), "Missing provider or query coverage");
        System.out.println("Distinct links from providers " + providers.size() + " and consumers " + queries.size());
    }

    public static void main(String[] args) throws Exception {
        check(args.length == 3, "Expected ABI, optimization inventory and compiled fixtures");
        var surface = Files.readAllLines(Path.of(args[0]));
        var stages = new ArrayList<>(List.of("baseline", "incremental", "clean", "disabled"));
        var passes = Files.readAllLines(Path.of(args[1]));
        check(!passes.isEmpty(), "Missing optimization inventory");
        for (var pass : passes) stages.add("without_" + pass);
        var root = Path.of(args[2]);
        for (var stage : stages) {
            for (var module : List.of("kotlin", "lite", "dsl")) {
                var files = root.resolve(stage).resolve(module);
                System.out.println("Checking " + files);
                checkModule(surface, read(files));
            }
        }
    }
}
