#!/usr/bin/env bash
# runs the relational joins step (EnrichJoins)
#
# fixture mode (generated data, local[*], no cluster needed):
#   scripts/run-joins.sh fixture [repos] [files]
#   writes data/joins-fixture/ and results/joins.json (labelled "synthetic-fixture") and results/join-plans/
#
# real corpus on a cluster (needs spark-submit and the shaded jar from `scripts/mvn.sh -B -q package`):
#   scripts/run-joins.sh submit <input> <output> [extra EnrichJoins options]
#   <input> holds corpus.parquet, repos.parquet, repo_rank.tsv; the master comes from SPARK_MASTER
set -e
cd "$(dirname "$0")/.."
mode="$1"
shift || true

opens="--add-opens=java.base/java.lang=ALL-UNNAMED --add-opens=java.base/java.lang.invoke=ALL-UNNAMED --add-opens=java.base/java.lang.reflect=ALL-UNNAMED --add-opens=java.base/java.io=ALL-UNNAMED --add-opens=java.base/java.net=ALL-UNNAMED --add-opens=java.base/java.nio=ALL-UNNAMED --add-opens=java.base/java.util=ALL-UNNAMED --add-opens=java.base/java.util.concurrent=ALL-UNNAMED --add-opens=java.base/java.util.concurrent.atomic=ALL-UNNAMED --add-opens=java.base/sun.nio.ch=ALL-UNNAMED --add-opens=java.base/sun.nio.cs=ALL-UNNAMED --add-opens=java.base/sun.security.action=ALL-UNNAMED --add-opens=java.base/sun.util.calendar=ALL-UNNAMED"

if [ "$mode" = "fixture" ]; then
  repos="${1:-100}"
  files="${2:-20000}"
  if [ -d /opt/homebrew/opt/openjdk@17 ]; then
    export JAVA_HOME=/opt/homebrew/opt/openjdk@17
    export PATH="$JAVA_HOME/bin:$PATH"
  fi
  bash scripts/mvn.sh -B -q -pl ursa-batch -am compile dependency:build-classpath \
    -Dmdep.includeScope=test -Dmdep.outputFile=target/cp.txt
  cp="ursa-batch/target/classes:$(cat ursa-batch/target/cp.txt)"
  java $opens -cp "$cp" ca.uwaterloo.ursa.joins.JoinFixture --output data/joins-fixture --repos "$repos" --files "$files"
  java $opens -cp "$cp" ca.uwaterloo.ursa.joins.EnrichJoins --input data/joins-fixture \
    --output data/joins-fixture-out --results results --input-label synthetic-fixture
elif [ "$mode" = "submit" ]; then
  input="$1"
  output="$2"
  shift 2
  spark-submit --class ca.uwaterloo.ursa.joins.EnrichJoins --master "${SPARK_MASTER:?set SPARK_MASTER}" \
    ursa-batch/target/ursa-batch-1.0.jar --input "$input" --output "$output" --input-label real-corpus "$@"
else
  echo "usage: scripts/run-joins.sh fixture [repos] [files] | submit <input> <output> [options]" >&2
  exit 1
fi
