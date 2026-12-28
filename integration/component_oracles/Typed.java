import io.heapy.reflekt.model.ClassOperation;
import io.heapy.reflekt.plugin.analysis.DefaultArguments;
import io.heapy.reflekt.plugin.analysis.DefaultArgumentsKt;
import io.heapy.reflekt.plugin.analysis.IndexScope;
import io.heapy.reflekt.plugin.generation.MetadataBatchesKt;
import io.heapy.reflekt.plugin.optimization.CompactMetadataKt;
import io.heapy.reflekt.plugin.optimization.MemberLookupFusion;
import io.heapy.reflekt.plugin.optimization.SharedReferences;
import io.heapy.reflekt.plugin.recognition.ReflectionRecognizer;
import io.heapy.reflekt.plugin.recognition.Rule;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.jetbrains.kotlin.backend.common.extensions.IrGenerationExtension;
import org.jetbrains.kotlin.backend.common.extensions.IrPluginContext;
import org.jetbrains.kotlin.compiler.plugin.CompilerPluginRegistrar;
import org.jetbrains.kotlin.config.CompilerConfiguration;
import org.jetbrains.kotlin.ir.declarations.*;
import org.jetbrains.kotlin.ir.expressions.*;

public final class Typed extends CompilerPluginRegistrar {
    @Override public String getPluginId() { return "reflekt.typed.observations"; }
    @Override public boolean getSupportsK2() { return true; }
    @Override public void registerExtensions(ExtensionStorage storage, CompilerConfiguration config) {
        storage.registerExtension(IrGenerationExtension.Companion, new Capture(config));
    }

    /** Read actual K2 IR before lowering. Leave generation to the ordinary backend. */
    private static final class Capture implements IrGenerationExtension {
        final CompilerConfiguration config;
        final Map<String, IrClass> classes = new TreeMap<>();
        final Map<String, IrSimpleFunction> functions = new TreeMap<>();

        Capture(CompilerConfiguration config) { this.config = config; }

        @Override public void generate(IrModuleFragment module, IrPluginContext context) {
            Probe.stamp();
            for (var file : module.getFiles()) {
                for (var d : file.getDeclarations()) {
                    if (d instanceof IrClass c) classes.put(c.getName().asString(), c);
                    if (d instanceof IrSimpleFunction f) functions.put(f.getName().asString(), f);
                }
            }
            switch (System.getProperty("phase.contract")) {
                case "compact" -> compact(context);
                case "inline" -> inline();
                case "defaults" -> defaults();
                case "lookup" -> lookup(context);
                case "scope" -> scope(context);
                case "shared" -> shared(context);
                default -> throw new IllegalArgumentException("Unspecified phase");
            }
        }

        IrSimpleFunction method(String owner, String name) {
            return classes.get(owner).getDeclarations().stream()
                    .filter(d -> d instanceof IrSimpleFunction fn && fn.getName().asString().equals(name))
                    .map(d -> (IrSimpleFunction) d).findFirst().orElseThrow();
        }

        void compact(IrPluginContext context) {
            for (var name : List.of("Plain", "Labeled", "Row", "Generic", "Nested", "LabeledClass", "Sub", "Ancestor")) {
                Probe.emit("facts." + name, CompactMetadataKt.hasPlainClassFacts(classes.get(name), context));
            }
            for (var name : List.of("noArgs", "one", "many", "withDefault", "spread", "delayed", "token",
                    "contextual", "anonymous", "extend", "annotated", "parameterOnly", "deep", "equals", "toString", "hashCode")) {
                var function = method("Slots", name);
                Probe.emit("signature." + name, CompactMetadataKt.hasPlainSignature(function, null));
            }
            for (var d : classes.get("Features").getDeclarations()) {
                if (d instanceof IrProperty property) {
                    Probe.emit("getter." + property.getName().asString(),
                            CompactMetadataKt.hasPlainSignature(property.getGetter(), property));
                }
            }
            for (var name : List.of("Plain", "Slots", "DecoratedAny")) {
                for (var method : List.of("equals", "hashCode", "toString")) {
                    Probe.emit("any." + name + "." + method,
                            CompactMetadataKt.hasStandardAnyParameters(method(name, method)));
                }
            }
        }

        void inline() {
            for (var name : List.of("Plain", "ConstructorOnly", "OnClass", "OnMember")) {
                for (var separate : List.of(true, false)) {
                    Probe.emit("inline." + name + "." + separate,
                            MetadataBatchesKt.canInlineTables(classes.get(name), separate));
                }
            }
        }

        String route(IrSimpleFunction fn) {
            DefaultArguments answer = DefaultArgumentsKt.analyzeDefaults(fn);
            if (answer instanceof DefaultArguments.Local) return "local";
            if (answer instanceof DefaultArguments.KotlinDispatch d)
                return "dispatch." + owner(d.getDeclaration()) + "." + d.getSlots();
            if (answer instanceof DefaultArguments.Inherited d)
                return "inherited." + owner(d.getDeclaration()) + "." + d.getSlots();
            throw new IllegalStateException(answer.getClass().getName());
        }

        String owner(IrSimpleFunction fn) {
            return ((IrClass) fn.getParent()).getName().asString() + "." + fn.getName().asString();
        }

        void defaults() {
            for (var type : List.of("Defaults", "Override", "Inherit")) {
                for (var method : List.of("local", "two", "four")) {
                    Probe.emit("defaults." + type + "." + method, route(method(type, method)));
                }
            }
            for (int n : List.of(31, 32, 33)) {
                Probe.emit("slots." + n, route(method("Edges", "mask" + n)));
            }
        }

        void lookup(IrPluginContext context) {
            var recognizer = new ReflectionRecognizer(context.getIrBuiltIns().getThrowableClass().getOwner());
            var fusion = new MemberLookupFusion(context, recognizer);
            for (var entry : functions.entrySet()) {
                IrSimpleFunction fn = entry.getValue();
                var body = (IrBlockBody) fn.getBody();
                var value = ((IrReturn) body.getStatements().get(0)).getValue();
                var hit = fusion.analyze((IrCall) value);
                String answer = "none";
                if (hit != null) {
                    boolean same = hit.getReceiver() instanceof IrGetValue get &&
                            get.getSymbol() == fn.getParameters().get(0).getSymbol();
                    var rule = hit.getOperation().getRule();
                    String query = rule instanceof Rule.ClassQuery q ? q.getOperation().name() : "other";
                    answer = query + ":" + hit.getName() + ":" + same + ":" + (hit.getRead() != null) + ":" + hit.getLite();
                }
                Probe.emit(entry.getKey(), answer);
            }
        }

        void scope(IrPluginContext context) {
            var any = new IndexScope(Set.of(), config, context);
            var custom = new IndexScope(Set.of("contract.Facade", "contract.Plain", "contract.peer.*"), config, context);
            var local = (IrFile) classes.get("Plain").getParent();
            for (var typeName : List.of("Plain", "Hidden", "Internal", "Facade", "PrivateFacade", "External")) {
                var type = classes.get(typeName);
                Probe.emit("local." + typeName, any.inCurrentModule(type));
                Probe.emit("included." + typeName, custom.included(type));
                Probe.emit("origin." + typeName, any.origin(type, local, ClassOperation.MEMBERS));
                Probe.emit("filtered." + typeName, custom.origin(type, local, ClassOperation.MEMBERS));
                Probe.emit("companion." + typeName, any.origin(type, local, ClassOperation.COMPANION_OBJECT_INSTANCE));
            }
            Probe.emit("filtered.companion", custom.origin(classes.get("Facade"), local, ClassOperation.COMPANION_OBJECT_INSTANCE));
            var body = (IrBlockBody) functions.get("localType").getBody();
            Probe.emit("included.localClass", custom.included((IrClass) body.getStatements().get(0)));
            var first = any.annotationAccess(local);
            Probe.emit("cache.sameFile", first == any.annotationAccess(local));
            Probe.emit("cache.otherFile", first == any.annotationAccess((IrFile) classes.get("External").getParent()));
            var stdlib = context.getIrBuiltIns().getStringClass().getOwner();
            Probe.emit("local.String", any.inCurrentModule(stdlib));
            Probe.emit("origin.String", custom.origin(stdlib, local, ClassOperation.MEMBERS));
            for (var name : List.of("Plain", "Quiet", "Layered", "Busy", "Stateful", "Both", "Platform", "Standard", "Derived")) {
                var type = classes.get(name);
                Probe.emit("linked." + name, any.linksMembers(type));
                Probe.emit("flags." + name, any.classModifiers(type));
                Probe.emit("cached." + name, any.linksMembers(type));
            }
        }

        IrProperty property(IrClass type, String name) {
            for (var d : type.getDeclarations()) {
                if (d instanceof IrProperty p && p.getName().asString().equals(name)) return p;
            }
            throw new IllegalArgumentException(name);
        }

        IrCall call(IrSimpleFunction function) {
            var body = (IrBlockBody) function.getBody();
            return (IrCall) ((IrReturn) body.getStatements().get(0)).getValue();
        }

        void shared(IrPluginContext context) {
            var refs = new SharedReferences(context);
            var owner = classes.get("Descriptor");
            for (var d : owner.getDeclarations()) {
                if (d instanceof IrConstructor c) {
                    Probe.emit("ctor", refs.signature(c, owner, null));
                } else if (d instanceof IrSimpleFunction fn) {
                    Probe.emit("fn." + fn.getName().asString(), refs.signature(fn, owner, null));
                } else if (d instanceof IrProperty p) {
                    Probe.emit("prop." + p.getName().asString(), refs.signature(p.getGetter(), owner, p));
                }
            }
            for (var name : List.of("Box", "Hidden", "Singleton", "Wrapped", "External")) {
                var c = classes.get(name);
                var p = property(c, "value");
                Probe.emit("owner." + name, refs.signature(p.getGetter(), c, p));
            }
            for (var d : classes.get("Nest").getDeclarations()) {
                if (d instanceof IrClass c && c.getName().asString().equals("Inner")) {
                    var p = property(c, "value");
                    Probe.emit("owner.Inner", refs.signature(p.getGetter(), c, p));
                }
            }
            var file = (IrFile) owner.getParent();
            for (String phase : List.of("before", "after")) {
                if (phase.equals("after")) {
                    for (var fn : functions.values()) refs.read(call(fn), file);
                }
                var reads = classes.get("Reads");
                for (String name : List.of("left", "right", "index")) {
                    var p = property(reads, name);
                    Probe.emit("read." + phase + "." + name, refs.signature(p.getGetter(), reads, p));
                }
                var external = classes.get("External");
                var p = property(external, "value");
                Probe.emit("read." + phase + ".external", refs.signature(p.getGetter(), external, p));
            }
        }
    }
}
