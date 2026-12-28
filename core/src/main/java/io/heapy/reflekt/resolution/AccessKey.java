package io.heapy.reflekt.resolution;

import io.heapy.reflekt.access.AccessGrant;
import java.lang.ref.Reference;
import java.lang.ref.ReferenceQueue;
import java.lang.ref.WeakReference;
import java.util.HashMap;
import kotlin.reflect.KCallable;

// First use of a public flag initializes the table. Checked views own their grants directly.
final class AccessKey extends WeakReference<KCallable<?>> {
    private static final ReferenceQueue<KCallable<?>> queue = new ReferenceQueue<>();
    private static final HashMap<AccessKey, AccessGrant> grants = new HashMap<>();

    private final int hash;

    private AccessKey(KCallable<?> target) {
        super(target, queue);
        hash = System.identityHashCode(target);
    }

    @Override public int hashCode() { return hash; }

    @Override public boolean equals(Object other) {
        if (this == other) return true;
        if (!(other instanceof AccessKey)) return false;
        KCallable<?> target = get();
        return target != null && target == ((AccessKey) other).get();
    }

    // No comparison calls user code or retains a bound receiver.
    static synchronized AccessGrant resolve(KCallable<?> target, int modifiers) {
        Reference<?> expired;
        while ((expired = queue.poll()) != null) grants.remove(expired);
        AccessKey key = new AccessKey(target);
        AccessGrant grant = grants.get(key);
        if (grant == null) {
            grant = new AccessGrant(null, modifiers);
            grants.put(key, grant);
        }
        return grant;
    }
}
