#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
version=${1:-2.5.0}
folder=build/consumer-$version
mkdir -p "$folder"
cp -R integration/. "$folder/"
file=$folder/app/src/main/kotlin/Added.kt
trap 'rm -f "$file"' EXIT
run() {
    ./gradlew -p "$folder" -Pcompiler="$version" -Pkotlin.incremental=true --console=plain "$@" :app:run > "$folder/output.log" 2>&1 || { cat "$folder/output.log"; exit 1; }
    grep -Fx "handlers=$expected" "$folder/output.log"
}
expected=local,remote
run clean
echo 'package demo; object Added : shared.Handler { override fun handle() = "added" }' > "$file"
expected=added,local,remote
run
echo 'package demo; object Added' > "$file"
expected=local,remote
run
echo 'package demo; object Added : shared.Handler { override fun handle() = "renamed" }' > "$file"
expected=local,remote,renamed
run
rm "$file"
expected=local,remote
run
