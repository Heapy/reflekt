package cases;

import java.util.ArrayList;
import java.util.List;

class HiddenJava {
    // A separate class records initialization without forcing HiddenJava to initialize.
    public static final class Trace {
        public static final List<String> events = new ArrayList<>();
    }

    static { Trace.events.add("hidden init"); }
    public HiddenJava() { Trace.events.add("hidden constructor"); }

    public static final class PublicNested {
        public PublicNested() { Trace.events.add("public nested"); }
    }

    public static final class PrivateConstructor {
        private PrivateConstructor() { Trace.events.add("private constructor"); }
    }
}
