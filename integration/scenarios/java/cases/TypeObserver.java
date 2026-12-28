package cases;

import kotlin.reflect.KType;

final class TypeObserver {
    // An untransformed caller sees the KType implementation's own list.
    static int annotationCount(KType type) {
        return type.getAnnotations().size();
    }
}
