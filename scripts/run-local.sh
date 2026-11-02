#!/usr/bin/env bash
# runs one ursa job in spark local mode (no cluster needed)
# usage: scripts/run-local.sh <fully.qualified.Class> [args...]
# example: scripts/run-local.sh ca.uwaterloo.ursa.corpus.CorpusBuilder --input data/raw --output data/pilot
set -euo pipefail
root="$(cd "$(dirname "$0")/.." && pwd)"
if [ -d /opt/homebrew/opt/openjdk@17 ]; then
  export JAVA_HOME=/opt/homebrew/opt/openjdk@17
fi
java_bin="${JAVA_HOME:+$JAVA_HOME/bin/}java"
opens="--add-opens=java.base/java.lang=ALL-UNNAMED --add-opens=java.base/java.lang.invoke=ALL-UNNAMED --add-opens=java.base/java.lang.reflect=ALL-UNNAMED --add-opens=java.base/java.io=ALL-UNNAMED --add-opens=java.base/java.net=ALL-UNNAMED --add-opens=java.base/java.nio=ALL-UNNAMED --add-opens=java.base/java.util=ALL-UNNAMED --add-opens=java.base/java.util.concurrent=ALL-UNNAMED --add-opens=java.base/java.util.concurrent.atomic=ALL-UNNAMED --add-opens=java.base/sun.nio.ch=ALL-UNNAMED --add-opens=java.base/sun.nio.cs=ALL-UNNAMED --add-opens=java.base/sun.security.action=ALL-UNNAMED --add-opens=java.base/sun.util.calendar=ALL-UNNAMED"
# spark is a provided dependency, so use the module classes plus the resolved classpath
if [ ! -f "$root/ursa-batch/target/cp.txt" ]; then
  bash "$root/scripts/mvn.sh" -B -q -pl ursa-batch -am package -DskipTests dependency:build-classpath -Dmdep.outputFile=target/cp.txt
fi
cp="$root/ursa-batch/target/classes:$(cat "$root/ursa-batch/target/cp.txt")"
class="$1"
shift
# shellcheck disable=SC2086
exec "$java_bin" $opens -Dspark.master="${SPARK_MASTER:-local[4]}" -cp "$cp" "$class" "$@"
