#!/usr/bin/env bash
# Builds the desktop engine and runs one job with the synthetic sample song.
# Usage: tools/host-harness/run.sh <backbone.gguf> <vae.gguf> <out_base> [seconds=5] [steps=4] [split_layer=0]
# split_layer > 0 runs the two-session split with a second CPU backend standing in for HTP1
# (YUE2_TEST_SPLIT_DEVICE=CPU, a test hook): the output must match split_layer=0 bit for bit.
set -euo pipefail
H="$(cd "$(dirname "$0")" && pwd)"; REPO="$(cd "$H/../.." && pwd)"; B="$H/build"
(cd "$REPO" && ./gradlew -q :yue2-core:jar)
cmake -S "$H" -B "$B" >/dev/null && cmake --build "$B" -j"$(nproc 2>/dev/null || sysctl -n hw.ncpu)" >/dev/null
STDLIB="$(find "$HOME/.gradle/caches/modules-2" -name 'kotlin-stdlib-2*.jar' ! -name '*sources*' | sort | tail -1)"
CP="$B/classes:$REPO/yue2-core/build/libs/yue2-core.jar:$STDLIB"
mkdir -p "$B/classes" && javac -cp "$CP" -d "$B/classes" $(find "$H/java" -name '*.java')
SPLIT="${6:-0}"; ENV=(); [ "$SPLIT" -gt 0 ] && ENV=(env YUE2_TEST_SPLIT_DEVICE=CPU)
"${ENV[@]}" java -cp "$CP" com.postcog.yue2.runtime.engine.Harness "$B/libyue2engine.so" \
  "$1" "$2" "$(realpath -m "$3")" "${4:-5}" "${5:-4}" 0 "$SPLIT"
