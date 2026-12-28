package external;

public class InternalPaths {
    public static class Methods extends raw.MethodParent {}
    public static class Properties extends raw.PropertyParent {}
    public static class PublicOverride extends raw.MutableParent {}
    public static class Shadow extends raw.CollisionParent {
        public int key() { return 85; }
        public int getAnswer() { return 86; }
    }
    public static class Published extends raw.PublishedParent {
        @Override public int key() { return 92; }
    }
}
