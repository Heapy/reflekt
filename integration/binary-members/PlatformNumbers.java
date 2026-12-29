package external;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

public class PlatformNumbers<T> {
    public int primitive(int input) { return input; }
    public Integer boxed(Integer input) { return input; }
    public @NotNull Integer enhanced(@NotNull Integer input) { return input; }
    public @Nullable Integer optional(@Nullable Integer input) { return input; }
    public <E extends Integer> E constrained(E input) { return input; }
    public @NotNull T required(@NotNull T input) { return input; }
    public @Nullable T loose(@Nullable T input) { return input; }
}
