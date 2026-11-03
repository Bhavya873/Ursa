#!/usr/bin/env bash
# submits a class from the shaded jar to the spark standalone cluster (client mode, driver in spark-master)
# usage: scripts/submit.sh ca.uwaterloo.ursa.corpus.CorpusBuilder --input /data/raw --output hdfs://namenode:8020/ursa/corpus
# leading --conf k=v pairs are passed to spark-submit, e.g. scripts/submit.sh --conf spark.cores.max=2 <Class> ...
# inside containers: jar is /jars/ursa-batch-1.0.jar, data dir is /data, results dir is /results
set -euo pipefail
if [ $# -lt 1 ]; then
  echo "usage: $0 <fully.qualified.Class> [args...]" >&2
  exit 2
fi
root="$(cd "$(dirname "$0")/.." && pwd)"
confs=()
while [ "${1:-}" = "--conf" ]; do
  confs+=(--conf "$2")
  shift 2
done
class="$1"
shift
if [ ! -f "$root/ursa-batch/target/ursa-batch-1.0.jar" ]; then
  echo "missing ursa-batch/target/ursa-batch-1.0.jar, run: scripts/mvn.sh -B -q -pl ursa-batch -am package" >&2
  exit 1
fi
docker-compose -f "$root/infra/compose/docker-compose.yml" exec -T -w /tmp spark-master \
  /opt/spark/bin/spark-submit \
  --master spark://spark-master:7077 \
  --conf spark.driver.host=spark-master \
  --conf spark.jars.ivy=/tmp/.ivy \
  --conf spark.hadoop.dfs.replication=2 \
  --conf spark.eventLog.enabled=true \
  --conf spark.eventLog.dir=file:/data/eventlog \
  ${confs[@]+"${confs[@]}"} \
  --class "$class" \
  /jars/ursa-batch-1.0.jar "$@"
