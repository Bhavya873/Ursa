#!/usr/bin/env bash
# submits a class from the shaded jar to the spark standalone cluster (client mode, driver in spark-master)
# usage: scripts/submit.sh ca.uwaterloo.ursa.corpus.CorpusBuilder --input /data/raw --output hdfs://namenode:8020/ursa/corpus
# inside containers: jar is /jars/ursa-batch-1.0.jar, data dir is /data, results dir is /results
set -euo pipefail
if [ $# -lt 1 ]; then
  echo "usage: $0 <fully.qualified.Class> [args...]" >&2
  exit 2
fi
root="$(cd "$(dirname "$0")/.." && pwd)"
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
  --class "$class" \
  /jars/ursa-batch-1.0.jar "$@"
