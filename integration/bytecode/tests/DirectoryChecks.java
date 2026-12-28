package limits.check;

import io.heapy.reflekt.DirectoryLinkerKt;
import io.heapy.reflekt.index.IndexSink;
import io.heapy.reflekt.index.ReflektDirectory;
import io.heapy.reflekt.index.ReflektIndex;
import kotlin.reflect.KCallable;
import kotlin.reflect.KClass;

import java.io.File;
import java.lang.reflect.Proxy;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Exercise the published linker's splits with real providers from the preceding Kotlin compilation. */
public final class DirectoryChecks {
    private static List<File> providers(Path packageDir) throws Exception {
        try (var files = Files.list(packageDir)) {
            return files.filter(file -> file.getFileName().toString().matches("ReflektIndex_[^$]+\\.class"))
                    .sorted().map(Path::toFile).toList();
        }
    }

    // A real registration establishes ownership independently of the linker's name table.
    private static Set<String> declarations(ReflektIndex provider) {
        var result = new HashSet<String>();
        provider.register((IndexSink) Proxy.newProxyInstance(IndexSink.class.getClassLoader(),
                new Class<?>[] {IndexSink.class}, (proxy, method, args) -> {
                    String name = args[0] instanceof KClass<?> type
                            ? type.getQualifiedName() : ((KCallable<?>) args[0]).getName();
                    if (name == null || !result.add(name)) throw new AssertionError("Invalid declaration " + name);
                    return null;
                }));
        if (result.isEmpty()) throw new AssertionError("Empty provider " + provider);
        return result;
    }

    private static void verify(Path output, List<File> input, int expected, int types) throws Exception {
        var names = DirectoryLinkerKt.linkDirectories(input, output.toFile());
        if (names.size() != expected) throw new AssertionError(names);
        var providers = new HashSet<String>();
        var loaded = new HashSet<String>();
        try (var loader = new URLClassLoader(new URL[] { output.toUri().toURL() }, DirectoryChecks.class.getClassLoader())) {
            for (String name : names) {
                var directory = loader.loadClass(name).asSubclass(ReflektDirectory.class).getConstructor().newInstance();
                if (directory.getSize() > 256 || directory.file("limits.missing") != -1) throw new AssertionError(name);
                int count = 0;
                for (int i = 0; i < directory.getSize(); i++) {
                    var provider = directory.provider(i);
                    if (!providers.add(provider.getClass().getName())) throw new AssertionError("Repeated " + provider);
                    for (String target : declarations(provider)) {
                        if (!loaded.add(target) || directory.file(target) != i) throw new AssertionError(target);
                        count++;
                    }
                }
                if (count > 1024) throw new AssertionError("Too many types in " + name);
            }
        }
        if (loaded.size() != types || providers.size() != input.size()) throw new AssertionError(output);
    }

    private static void checkDeclarations(Path classes, String prefix, int count) throws Exception {
        String group = prefix + count;
        var expected = new HashSet<String>();
        for (int i = 0; i < count; i++) {
            expected.add(switch (prefix) {
                case "c" -> "limits." + group + ".C" + i;
                case "mixed" -> i < 32 ? "limits." + group + ".C" + i : (i < 64 ? "p" : "f") + i;
                default -> prefix + i;
            });
        }
        for (var file : providers(classes.resolve("limits/" + group))) {
            var name = "limits." + group + "." + file.getName().replace(".class", "");
            var provider = Class.forName(name).asSubclass(ReflektIndex.class).getConstructor().newInstance();
            for (var declaration : declarations(provider)) {
                if (!expected.remove(declaration)) throw new AssertionError(group + ": " + declaration);
            }
        }
        if (!expected.isEmpty()) throw new AssertionError("Missing declarations " + expected);
    }

    public static void main(String[] args) throws Exception {
        Path classes = Path.of(args[0]);
        Path output = Path.of(args[1]);
        for (String prefix : List.of("c", "p", "f", "mixed")) {
            for (int n : new int[] {95, 96, 97}) checkDeclarations(classes, prefix, n);
        }
        var singles = providers(classes.resolve("limits/one"));
        var bulk = providers(classes.resolve("limits/bulk"));
        if (singles.size() != 257 || bulk.size() != 11) throw new AssertionError("Missing Kotlin providers");
        for (int files : new int[] {255, 256, 257}) {
            verify(output.resolve("files" + files), singles.subList(0, files), files <= 256 ? 1 : 2, files);
        }
        for (int types : new int[] {1023, 1024, 1025}) {
            var input = new ArrayList<>(bulk);
            input.addAll(singles.subList(0, types - 1023));
            verify(output.resolve("types" + types), input, types <= 1024 ? 1 : 2, types);
        }
        System.out.println("Verified directory file and type boundaries");
    }
}
