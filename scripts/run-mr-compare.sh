#!/usr/bin/env bash
# runs PairsPMI and StripesPMI (Hadoop local runner) on a generated synthetic input and writes
# results/mr-pairs-vs-stripes.json from the job counters the drivers measured
# usage: scripts/run-mr-compare.sh [lines] [threshold]
set -euo pipefail

LINES="${1:-12000}"
THRESHOLD="${2:-10}"
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
WORK="$(mktemp -d "${TMPDIR:-/tmp}/ursa-mr-compare.XXXXXX")"
JAR="$ROOT/ursa-batch/target/ursa-batch-1.0.jar"

if [ -z "${JAVA_HOME:-}" ] && [ -d /opt/homebrew/opt/openjdk@17 ]; then
  export JAVA_HOME=/opt/homebrew/opt/openjdk@17
fi
if [ -n "${JAVA_HOME:-}" ]; then
  export PATH="$JAVA_HOME/bin:$PATH"
fi

if [ ! -f "$JAR" ]; then bash "$ROOT/scripts/mvn.sh" -B -q -f "$ROOT/pom.xml" -pl ursa-batch -am package -DskipTests; fi

# synthetic corpus: each line is one "file" of identifier tokens, drawn from a skewed vocabulary
# plus a topic pool so that some tokens really do co-occur (fixed seed, so the input is reproducible)
awk -v lines="$LINES" 'BEGIN {
  srand(42); vocab = 4000; topics = 60; pool = 40;
  for (n = 0; n < lines; n++) {
    t = int(rand() * topics); count = 15 + int(rand() * 30); line = "";
    for (k = 0; k < count; k++) {
      if (rand() < 0.5) { w = "topic" t "word" int(rand() * pool) }
      else { w = "tok" int(vocab * rand() * rand() * rand()) }
      line = line (k ? " " : "") w
    }
    print line
  }
}' > "$WORK/input.txt"

# log4j is a provided dependency (a Spark cluster supplies it), so add it to the classpath for a standalone run
LOG4J_DIR="$HOME/.m2/repository/org/apache/logging/log4j"
LOG4J_CP="$LOG4J_DIR/log4j-1.2-api/2.20.0/log4j-1.2-api-2.20.0.jar:$LOG4J_DIR/log4j-api/2.20.0/log4j-api-2.20.0.jar:$LOG4J_DIR/log4j-core/2.20.0/log4j-core-2.20.0.jar"

INPUT_BYTES=$(wc -c < "$WORK/input.txt" | tr -d ' ')
for tool in PairsPMI StripesPMI; do
  java -cp "$JAR:$LOG4J_CP" "ca.uwaterloo.ursa.mapreduce.$tool" \
    --input "$WORK/input.txt" --output "$WORK/$tool-out" --tempdir "$WORK/$tool-temp" \
    --threshold "$THRESHOLD" --metrics "$WORK/$tool.json" > "$WORK/$tool.log" 2>&1
done

mkdir -p "$ROOT/results"
{
  printf '{"input":"synthetic","lines":%s,"input_bytes":%s,"threshold":%s,"runner":"hadoop local runner (single JVM)",\n' \
    "$LINES" "$INPUT_BYTES" "$THRESHOLD"
  printf '"pairs":%s,\n' "$(cat "$WORK/PairsPMI.json")"
  printf '"stripes":%s}\n' "$(cat "$WORK/StripesPMI.json")"
} > "$ROOT/results/mr-pairs-vs-stripes.json"

echo "wrote $ROOT/results/mr-pairs-vs-stripes.json (work dir $WORK)"
