#!/usr/bin/env bash
# Runs SymProbe on classes of published Apache Commons libraries, then compiles and runs the
# generated tests against the same libraries. docs/evaluation.md discusses the results.
#
# Usage: scripts/evaluate.sh [OUTPUT_DIRECTORY]
set -euo pipefail

root=$(cd "$(dirname "$0")/.." && pwd)
out=$(mkdir -p "${1:-$root/build/evaluation}" && cd "${1:-$root/build/evaluation}" && pwd)
maven=https://repo1.maven.org/maven2
seconds_per_method=5

fetch() { # GROUP_PATH ARTIFACT VERSION
    local file="$2-$3.jar"
    [[ -f "$out/$file" ]] || curl -sSfL -o "$out/$file" "$maven/$1/$2/$3/$file"
}

fetch org/apache/commons commons-lang3 3.17.0
fetch org/apache/commons commons-math3 3.6.1
fetch commons-codec commons-codec 1.17.1
fetch org/junit/platform junit-platform-console-standalone 1.11.4

"$root/gradlew" -q -p "$root" fatJar

evaluate() { # LIBRARY CLASS
    local library="$out/$1" name=$2 status=0 start=$SECONDS
    local tests="$out/tests/$name" classes="$out/classes/$name"
    local junit="$out/junit-platform-console-standalone-1.11.4.jar"
    rm -rf "$tests" "$classes"
    java -jar "$root/build/libs/symprobe.jar" "$library" -m "$name" -v \
        --timeout "$seconds_per_method" -t "$tests" > "$out/$name.txt" || status=$?
    if ((status > 1)); then
        echo "$name: analysis failed with exit code $status" >&2
        return 1
    fi
    echo "$name ($((SECONDS - start)) s): $(grep 'method(s) analysed' "$out/$name.txt")"

    mkdir -p "$classes"
    find "$tests" -name '*.java' -print0 \
        | xargs -0 javac -nowarn -d "$classes" -cp "$library:$junit"
    java -ea -jar "$junit" execute --class-path "$classes:$library" --scan-class-path "$classes" \
        --details=summary --disable-banner > "$out/$name-junit.txt" 2>&1 || true
    grep -E 'tests (successful|failed)' "$out/$name-junit.txt" | sed 's/^/    /'
}

for name in ArrayUtils BooleanUtils CharUtils Conversion NumberUtils; do
    evaluate commons-lang3-3.17.0.jar "$name"
done
for name in ArithmeticUtils MathArrays; do
    evaluate commons-math3-3.6.1.jar "$name"
done
for name in BinaryCodec Hex MurmurHash3; do
    evaluate commons-codec-1.17.1.jar "$name"
done
