package architecture;

import java.nio.file.*;
import java.util.*;
import static architecture.Bytecode.*;

/** Compare the actual operations consumer and its generated providers with the producer's reviewed surface. */
public final class GeneratedLinks {
    private static Set<String> definitions(Collection<String> surface) {
        Set<String> result = new HashSet<>();
        for (String line : surface) {
            if (line.startsWith("class ")) continue;
            String[] parts = line.split(" ", 4);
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

    static void checkModule(Collection<String> surface, Map<String, Bytecode> classes) {
        var definitions = definitions(surface);
        var providers = new TreeSet<String>();
        var queries = new TreeSet<String>();
        for (var entry : classes.entrySet()) {
            var name = entry.getKey();
            var links = name.contains("/ReflektIndex_") || name.contains("/ReflektDirectory_") ? providers : queries;
            collect(links, entry.getValue().calls, "");
            collect(links, entry.getValue().fields, ":");
        }
        var missing = new TreeSet<>(providers);
        missing.addAll(queries);
        missing.removeAll(definitions);
        check(missing.isEmpty(), "Unrecorded generated ABI links\n" + String.join("\n", missing));
        check(!providers.isEmpty() && !queries.isEmpty(), "Missing provider or query coverage");
        System.out.println("Distinct links from providers " + providers.size() + " and consumers " + queries.size());
    }

    public static void main(String[] args) throws Exception {
        check(args.length > 1, "Missing generated consumer");
        var surface = Files.readAllLines(Path.of(args[0]));
        for (int i = 1; i < args.length; i++) {
            System.out.println("Checking " + args[i]);
            checkModule(surface, read(Path.of(args[i])));
        }
    }
}
