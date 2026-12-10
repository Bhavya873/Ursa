#!/usr/bin/env bash
# builds the index with both strategies and records timing and memory proxies in results/build.json
# usage: scripts/measure-index.sh [corpusDir] [label] [partitions] [resultsDir]
#   resultsDir is where build.json goes (default: results in the repo)
#   corpusDir holds corpus.parquet; without it a synthetic toy corpus is generated and labelled synthetic-toy
# memory proxies recorded per strategy:
#   maxHeldPostings: the most postings one task kept in memory (a whole partition for a3, one term for streaming)
#   peakExecutionMemoryBytes: largest Spark task peakExecutionMemory (does not see plain heap collections)
set -euo pipefail
root="$(cd "$(dirname "$0")/.." && pwd)"
corpus="${1:-}"
label="${2:-}"
partitions="${3:-4}"
results_dir="${4:-$root/results}"
if [ -d /opt/homebrew/opt/openjdk@17 ]; then
  export JAVA_HOME=/opt/homebrew/opt/openjdk@17
fi
java_bin="${JAVA_HOME:+$JAVA_HOME/bin/}java"
opens="--add-opens=java.base/java.lang=ALL-UNNAMED --add-opens=java.base/java.lang.invoke=ALL-UNNAMED --add-opens=java.base/java.lang.reflect=ALL-UNNAMED --add-opens=java.base/java.io=ALL-UNNAMED --add-opens=java.base/java.net=ALL-UNNAMED --add-opens=java.base/java.nio=ALL-UNNAMED --add-opens=java.base/java.util=ALL-UNNAMED --add-opens=java.base/java.util.concurrent=ALL-UNNAMED --add-opens=java.base/java.util.concurrent.atomic=ALL-UNNAMED --add-opens=java.base/sun.nio.ch=ALL-UNNAMED --add-opens=java.base/sun.nio.cs=ALL-UNNAMED --add-opens=java.base/sun.security.action=ALL-UNNAMED --add-opens=java.base/sun.util.calendar=ALL-UNNAMED"

# spark is a provided dependency, so run from the module classes plus the resolved dependency classpath
bash "$root/scripts/mvn.sh" -B -q -pl ursa-batch -am package -DskipTests dependency:build-classpath -Dmdep.outputFile=target/cp.txt
jar="$root/ursa-batch/target/classes:$(cat "$root/ursa-batch/target/cp.txt")"
work="$(mktemp -d)"

if [ -z "$corpus" ]; then
  corpus="$work/corpus"
  label="${label:-synthetic-toy}"
  # shellcheck disable=SC2086
  "$java_bin" $opens -cp "$jar" ca.uwaterloo.ursa.index.ToyCorpus --output "$corpus" --files 3000 > /dev/null 2>&1
fi
label="${label:-$corpus}"

now() { perl -MTime::HiRes=time -e 'printf "%.3f", time'; }

runs=""
for strategy in a3 streaming; do
  start="$(now)"
  # shellcheck disable=SC2086
  "$java_bin" $opens -cp "$jar" ca.uwaterloo.ursa.index.BuildIndex --input "$corpus" --output "$work/$strategy" \
    --partitions "$partitions" --strategy "$strategy" > /dev/null 2>&1
  end="$(now)"
  wall="$(perl -e "printf '%.3f', $end - $start")"
  metrics="$(tr -d '\n' < "$work/$strategy/build-metrics.json")"
  runs="$runs${runs:+,}{\"strategy\":\"$strategy\",\"wallSeconds\":$wall,\"metrics\":$metrics}"
done

mkdir -p "$results_dir"
echo "{\"input\":\"$label\",\"partitions\":$partitions,\"runs\":[$runs]}" > "$results_dir/build.json"
cat "$results_dir/build.json"
