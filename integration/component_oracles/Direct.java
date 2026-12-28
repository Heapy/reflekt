import io.heapy.reflekt.model.ClassEmissionKt;
import io.heapy.reflekt.model.ClassOperation;
import io.heapy.reflekt.plugin.generation.MetadataBatchesKt;
import io.heapy.reflekt.plugin.recognition.*;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.jetbrains.kotlin.descriptors.DescriptorVisibilities;
import org.jetbrains.kotlin.descriptors.Modality;
import org.jetbrains.kotlin.ir.declarations.*;
import org.jetbrains.kotlin.ir.declarations.impl.IrFactoryImpl;
import org.jetbrains.kotlin.ir.symbols.impl.IrSimpleFunctionSymbolImpl;
import org.jetbrains.kotlin.ir.symbols.impl.IrTypeParameterSymbolImpl;
import org.jetbrains.kotlin.ir.symbols.impl.IrValueParameterSymbolImpl;
import org.jetbrains.kotlin.ir.types.IrTypesKt;
import org.jetbrains.kotlin.name.Name;
import org.jetbrains.kotlin.types.Variance;

public final class Direct {
    static void emission() {
        for (ClassOperation op : ClassOperation.values()) {
            Probe.emit("name." + op.name(), ClassEmissionKt.getKotlinName(op));
            Probe.emit("stored." + op.name(), ClassEmissionKt.getStored(op));
            Probe.emit("members." + op.name(), ClassEmissionKt.getEmittedByMembers(op));
        }
    }

    static IrSimpleFunction declaration(int index, int arguments) {
        IrFactory factory = IrFactoryImpl.INSTANCE;
        IrDeclarationOrigin origin = IrDeclarationOrigin.Companion.getDEFINED();
        var symbol = new IrTypeParameterSymbolImpl();
        var variable = factory.createTypeParameter(0, 0, origin, Name.identifier("T"), symbol,
                Variance.INVARIANT, 0, false);
        var type = IrTypesKt.getDefaultType(symbol);
        var function = factory.createSimpleFunction(0, 0, origin, Name.identifier("group" + index),
                DescriptorVisibilities.PUBLIC, false, false, type, Modality.FINAL,
                new IrSimpleFunctionSymbolImpl(), false, false, false, false, false, null, false, null);
        variable.setParent(function);
        function.setTypeParameters(List.of(variable));
        var slots = new ArrayList<IrValueParameter>();
        for (int i = 0; i < arguments; i++) {
            var slot = factory.createValueParameter(0, 0, origin, IrParameterKind.Regular, Name.identifier("p" + i),
                    type, false, new IrValueParameterSymbolImpl(), null, false, false, false);
            slot.setParent(function);
            slots.add(slot);
        }
        function.setParameters(slots);
        return function;
    }

    static void batch() {
        var declarations = new ArrayList<IrDeclaration>();
        var indices = new ArrayList<Integer>();
        for (int i = 0; i < 40; i++) {
            declarations.add(declaration(i, 31));
            indices.add(i);
        }
        for (int[] range : List.of(new int[]{0, 1024}, new int[]{4, 1024}, new int[]{1, 2},
                new int[]{39, 32}, new int[]{8, 1024})) {
            int start = range[0], limit = range[1];
            String suffix = "." + start + "." + limit;
            var visits = new ArrayList<Integer>();
            int generic = MetadataBatchesKt.batchEnd(indices, start, limit, i -> {
                visits.add(i);
                return 32;
            });
            Probe.emit("typed" + suffix, MetadataBatchesKt.batchEnd(declarations, start, limit));
            Probe.emit("generic" + suffix, generic);
            Probe.emit("visits" + suffix, visits);
        }
        Probe.emit("generic.oversized", MetadataBatchesKt.batchEnd(List.of(1025, 1, 1), 0, 1024, i -> i));
    }

    static void empty() {
        Probe.emit("slots.0", MetadataBatchesKt.signatureSize(declaration(0, 0)));
        Probe.emit("typed.empty", MetadataBatchesKt.batchEnd(List.of(), 0, 1024));
        Probe.emit("generic.empty", MetadataBatchesKt.batchEnd(Collections.<Integer>emptyList(), 0, 1024, i -> i));
    }

    static void signatures() {
        for (int n : List.of(1, 2, 31, 32, 127)) {
            Probe.emit("slots." + n, MetadataBatchesKt.signatureSize(declaration(n, n)));
        }
    }

    static void keys() {
        for (String api : List.of("kotlin.reflect", "kotlinx.reflect.lite")) {
            int i = 0;
            for (String container : List.of(api + ".KClass", api + ".full", "foreign.KClass")) {
                for (String name : List.of("invoke", "toString", "equals", "hashCode", "call")) {
                    for (Form form : Form.values()) {
                        var signature = new Signature(container, "", name, form, "kotlin.Any", 0, List.of(), false);
                        Probe.emit("ordinary." + api + "." + i++, ReflectionOperationKt.isOrdinaryMethod(signature, api));
                    }
                }
            }
        }
        int index = 0;
        for (String name : List.of("call", "one two", "one|two", "one%two", "one,two", "λ + x", "Δ", "plus+name")) {
            var signature = new Signature("kotlin.reflect.full", "kotlin.reflect.KCallable", name, Form.FUNCTION,
                    "kotlin.Any", 2, List.of("kotlin.String", "p%,q|r", "x y"), true);
            var operation = new ReflectionOperation(Surface.KOTLIN, signature, Rule.Standard.INSTANCE, null);
            Probe.emit("key." + index++, ReflectionOperationKt.key(operation));
        }
        for (boolean value : List.of(true, false)) {
            Probe.emit("mayFallback." + value, new Rule.Helper("helper", TypeArguments.COPY, null, value).getMayFallback());
            Probe.emit("functionOnly." + value, new Rule.Callable(value).getFunctionOnly());
        }
    }

    public static void main(String[] args) {
        Probe.stamp();
        switch (args[0]) {
            case "emission" -> emission();
            case "batch" -> batch();
            case "empty" -> empty();
            case "signature" -> signatures();
            case "key" -> keys();
            default -> throw new IllegalArgumentException(args[0]);
        }
    }
}
