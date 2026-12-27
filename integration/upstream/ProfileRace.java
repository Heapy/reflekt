import java.io.File;
import java.util.Random;
import org.jetbrains.kotlin.gradle.plugin.statistics.BuildFinishBuildService;

/** Replay a file disappearing during the real KGP finish service's directory sort on JDK 17. */
public class ProfileRace {
    private static int reads;
    private static final int CHANGE = 55;

    private static File[] entries() {
        var times = new Random(3);
        var files = new File[32];
        for (int i = 0; i < files.length; i++) {
            boolean removed = i == 0;
            long time = times.nextInt(files.length) + 1;
            files[i] = new File("profile-" + i) {
                @Override public long lastModified() {
                    // File.lastModified returns zero after the entry disappears.
                    return ++reads >= CHANGE && removed ? 0 : time;
                }
            };
        }
        return files;
    }

    private static void collect(File folder, int initialReads) {
        reads = initialReads;
        BuildFinishBuildService.Companion.findV2FusFilesByBuildId$kotlin_gradle_plugin_common(folder, "test");
    }

    public static void main(String[] args) {
        var folder = new File("kotlin-profile") {
            @Override public File[] listFiles() { return entries(); }
        };
        collect(folder, -1000);  // Present throughout the sort.
        collect(folder, CHANGE); // Absent throughout the sort.
        collect(folder, 0);      // Disappears during the sort.
    }
}
