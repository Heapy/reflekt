#!/usr/bin/env bash
# JDK-only reproduction. Build the client once, then replace only annotation.jar.
set -euo pipefail
mkdir -p build/upstream
out=$(mktemp -d build/upstream/annotation-equality.XXXXXX)
echo "artifacts $out"
cd "$out"
mkdir -p api app bin
cat > app/Probe.java <<'JAVA'
package app;
import api.Text;

@Text final class First {}
@Text final class Second {}
@Text("fixed") final class Explicit {}

public final class Probe {
    interface Read { Object value(); }
    static void report(String label, Read read) {
        try {
            System.out.println(label + "=" + read.value());
        } catch (Throwable ex) {
            System.out.println(label + "!" + ex);
        }
    }
    public static void main(String[] args) {
        System.out.println("jdk=" + System.getProperty("java.specification.version"));
        Text first = First.class.getDeclaredAnnotation(Text.class);
        Text second = Second.class.getDeclaredAnnotation(Text.class);
        Text explicit = Explicit.class.getDeclaredAnnotation(Text.class);
        report("type", () -> first.annotationType().getName());
        report("read", first::value);
        report("explicit", explicit::value);
        report("self", () -> first.equals(first));
        report("unrelated", () -> first.equals("unrelated"));
        report("distinct", () -> first != second);
        report("same", () -> first.equals(second));
        report("vsExplicit", () -> first.equals(explicit));
        report("reverse", () -> explicit.equals(first));
        report("hash", first::hashCode);
        report("hashEqual", () -> first.hashCode() == second.hashCode());
        report("render", first::toString);
    }
}
JAVA
javac -version
for state in original removed changed; do
    case "$state" in
      original) expr=' default "old"' ;;
      removed) expr='' ;;
      changed) expr=' default "new"' ;;
    esac
    cat > api/Text.java <<JAVA
package api;
import java.lang.annotation.*;
@Retention(RetentionPolicy.RUNTIME)
public @interface Text { String value()$expr; }
JAVA
    mkdir "$state"
    javac --release 8 -d "$state" api/Text.java
    jar cf "$state.jar" -C "$state" api
    if [[ $state == original ]]; then
        javac --release 8 -cp original.jar -d bin app/Probe.java
        jar cf client.jar -C bin app
        shasum -a 256 client.jar > frozen.sha
    fi
done
if [[ $# == 0 ]]; then set -- java; fi
for vm in "$@"; do
    "$vm" -version 2>&1 | sed -n '/version "/p'
    for state in original removed changed original; do
        cp "$state.jar" annotation.jar
        shasum -a 256 -c frozen.sha
        echo "annotation.jar = $state"
        "$vm" -cp client.jar:annotation.jar app.Probe | tee "$state.out"
        grep -Fxq 'type=api.Text' "$state.out"
        grep -Fxq 'explicit=fixed' "$state.out"
        if [[ $state == removed ]] && grep -Fxq 'jdk=1.8' "$state.out"; then
            grep -Fxq 'self!java.lang.NullPointerException' "$state.out"
        else
            grep -Fxq 'self=true' "$state.out"
        fi
        grep -Fxq 'unrelated=false' "$state.out"
        grep -Fxq 'distinct=true' "$state.out"
        grep -Fxq 'reverse=false' "$state.out"
        grep -Fxq 'hashEqual=true' "$state.out"
        if [[ $state == removed ]]; then
            grep -Fq 'read!java.lang.annotation.IncompleteAnnotationException:' "$state.out"
            grep -Fxq 'render=@api.Text()' "$state.out"
            grep -Fxq 'hash=0' "$state.out"
            grep -Eq '^same!java[.]lang[.]NullPointerException(: .*|$)' "$state.out"
            grep -Eq '^vsExplicit!java[.]lang[.]NullPointerException(: .*|$)' "$state.out"
        else
            grep -Fxq 'same=true' "$state.out"
            grep -Fxq 'vsExplicit=false' "$state.out"
            if [[ $state == changed ]]; then grep -Fxq 'read=new' "$state.out"
            else grep -Fxq 'read=old' "$state.out"
            fi
        fi
    done
done
cat frozen.sha
