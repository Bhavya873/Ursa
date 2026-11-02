#!/usr/bin/env bash
# starts the hdfs + spark standalone cluster and waits until hdfs and both workers are up
# usage: scripts/cluster-up.sh
set -euo pipefail
root="$(cd "$(dirname "$0")/.." && pwd)"
mkdir -p "$root/data" "$root/results"
docker-compose -f "$root/infra/compose/docker-compose.yml" up -d

echo "waiting for two alive spark workers and two hdfs datanodes"
for i in $(seq 1 90); do
  workers=$(curl -s localhost:8080/json 2>/dev/null | grep -o '"state" *: *"ALIVE"' | wc -l | tr -d ' ' || true)
  datanodes=$(curl -s "localhost:9870/jmx?qry=Hadoop:service=NameNode,name=FSNamesystemState" 2>/dev/null | grep -o '"NumLiveDataNodes" *: *[0-9]*' | grep -o '[0-9]*$' || true)
  # the master json also has a master state field, so alive count is workers + 1
  if [ "${workers:-0}" -ge 3 ] && [ "${datanodes:-0}" -ge 2 ]; then
    echo "cluster ready: spark master ui http://localhost:8080  namenode ui http://localhost:9870"
    exit 0
  fi
  sleep 5
done
echo "cluster did not become ready in time" >&2
exit 1
