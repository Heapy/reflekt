package architecture;

import java.nio.file.*;
import java.util.*;
import static architecture.Bytecode.*;
import static org.objectweb.asm.Opcodes.ACC_ENUM;

public final class Architecture {
    private static Set<String> passes(Map<String, Bytecode> classes) {
        var result = new TreeSet<String>();
        for (var field : classes.get(ROOT + "Optimization").type.fields)
            if ((field.access & ACC_ENUM) != 0) result.add(field.name);
        check(!result.isEmpty(), "Missing optimization controls");
        return result;
    }

    public static void main(String[] args) throws Exception {
        Path ledger = Path.of(args[0]);
        Path reports = Files.createDirectories(Path.of(args[1]));
        var plugin = read(Path.of(args[2]));
        Boundaries.checkPackages("gradle-plugin", plugin);
        var runtime = new TreeMap<String, Bytecode>();
        var targets = new ArrayList<Path>();
        for (String argument : Arrays.copyOfRange(args, 3, args.length)) {
            var input = Path.of(argument);
            if (Files.isDirectory(input)) targets.add(input);
            else read(input).forEach((name, file) -> check(runtime.putIfAbsent(name, file) == null, "Duplicate " + name));
        }
        Boundaries.checkPackages("runtime", runtime);
        Boundaries.invocation(runtime);

        var controls = passes(plugin);
        check(IndexAbi.constants(plugin, "contract/IndexFormat").equals(IndexAbi.constants(runtime, "contract/IndexFormat")),
            "Gradle and runtime use different index formats");
        var wire = IndexAbi.constants(runtime, "contract/IndexFormat", "model/FlagsKt");
        check(!targets.isEmpty(), "No compiler target classes");
        for (var target : targets) {
            var compiler = read(target);
            System.out.println("Checking DevKit target " + target.getParent().getFileName());
            Boundaries.checkPackages("compiler", compiler);
            CompilerStages.verify(compiler);
            ArchitectureFixtures.stages(compiler);
            check(passes(compiler).equals(controls), "Compiler controls differ: " + target);
            check(IndexAbi.constants(compiler, "contract/IndexFormat", "model/FlagsKt").equals(wire),
                "Compiler wire values differ: " + target);
        }
        Files.write(reports.resolve("optimizations.txt"), controls);
        IndexAbi.verify(runtime, ledger, reports);
        ArchitectureFixtures.verify(runtime);
    }
}
