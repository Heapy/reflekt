#!/usr/bin/env bash
set -euo pipefail
# A JVM classpath archive need not end in a lower-case .jar. Keep the
# entry point and the service in separate archives to exercise both lookups.
folder=$1
version=$2
archives=$folder/minimal/build/archives
classes=$archives/classes
mkdir -p "$classes/META-INF/services"
cat > "$archives/Entry.java" <<'JAVA'
package archive;
public final class Entry {
    public static void main(String[] args) {
        if (Contribution.created != 1) throw new AssertionError(Contribution.created);
        System.out.println("Archived index OK");
    }
}
class Hidden {
    public static void main(String[] args) { throw new AssertionError(); }
}
JAVA
cat > "$archives/Contribution.java" <<'JAVA'
package archive;
import io.heapy.reflekt.contract.IndexFormat;
import io.heapy.reflekt.index.*;
public final class Contribution implements ReflektIndex {
    static int created;
    public Contribution() { created++; }
    public int formatVersion() { return IndexFormat.VERSION; }
    public void register(IndexSink sink) {}
}
JAVA
javac -proc:none -cp "$folder/app/build/closed/*" -d "$classes" "$archives/Entry.java" "$archives/Contribution.java"
echo archive.Contribution > "$classes/META-INF/services/io.heapy.reflekt.index.ReflektIndex"
jar --create --file "$archives/feature.zip" -C "$classes" archive/Contribution.class -C "$classes" META-INF/services
jar --create --file "$archives/app.JAR" -C "$classes" archive/Entry.class -C "$classes" archive/Hidden.class
launcher=(./gradlew -p "$folder" -Pcompiler="$version" -Parchives --no-build-cache --console=plain)
if "${launcher[@]}" -PentryPoint=archive.Hidden :minimal:compileReflektBootstrap > "$folder/hidden-main.log" 2>&1; then
    echo "Package-private entry point passed launcher validation" >&2
    exit 1
fi
grep -Fq 'Reflekt entry point archive.Hidden must be public' "$folder/hidden-main.log"
"${launcher[@]}" -PentryPoint=archive.Entry :minimal:closedRun > "$folder/archived-main.log" 2>&1 ||
    { tail -40 "$folder/archived-main.log" >&2; exit 1; }
grep -Fx 'Archived index OK' "$folder/archived-main.log"
