#!/usr/bin/env bash
# The vararg sentinel and the value passed to the target must come from the same captured slot.
set -euo pipefail
folder=$1
case "$2" in
    all|DIRECT_INVOCATION) checked=0 ;;
    *) checked=1 ;;
esac
for provider in "$folder"/probe/build/classes/kotlin/main/cases/ReflektIndex_*.class; do
    if [[ "$provider" != *'$'* ]] && LC_ALL=C grep -aFq 'cases/ArrayTarget' "$provider"; then
        javap -p -c "$provider"
    fi
done | awk -v checked="$checked" '
    function verify() {
        if (wide) {
            ++calls
            if (boundary != checked || (checked && (reads != 4 || sentinel != 1))) ++failed
        }
        wide = boundary = reads = sentinel = 0
    }
    !NF { verify() }
    /: aaload/ { ++reads }
    /\.isOmitted:/ { ++sentinel }
    /Method cases\/ArrayTarget\.wide:/ { wide = 1 }
    /\.invocationFailure:/ { ++boundary }
    END {
        verify()
        if (calls != 1 || failed) {
            print "Unexpected ArrayTarget.wide argument reads or invocation boundaries, checked=" checked
            exit 1
        }
    }
'
