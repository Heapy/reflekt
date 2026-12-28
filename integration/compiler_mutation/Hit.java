package io.heapy.reflekt.campaign;

import java.util.BitSet;

/** Loaded by the same DevKit target as the instrumented class, in a fresh compiler process. */
public final class Hit {
    private static final BitSet reached = new BitSet();

    public static synchronized void record(int site) {
        if (!reached.get(site)) {
            reached.set(site);
            System.err.println("Reflekt mutation site " + site);
        }
    }
}
