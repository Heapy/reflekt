package io.heapy.reflekt;

import io.heapy.reflekt.index.Catalog;
import io.heapy.reflekt.index.IndexSink;
import java.util.function.Consumer;
import kotlin.Unit;

final class CatalogFixture {
    // Exercise the generated provider ABI without installing a process-wide registry.
    static Catalog catalog(Consumer<IndexSink> register) {
        return new Catalog(sink -> {
            register.accept(sink);
            return Unit.INSTANCE;
        });
    }
}
