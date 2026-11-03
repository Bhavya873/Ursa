#!/usr/bin/env bash
# runs BuildIndex --strategy streaming on the cluster 3 times per config; appends "label<TAB>cores.max<TAB>partitions<TAB>run<TAB>app id<TAB>buildSeconds" to data/scaling.tsv
# usage: scripts/scaling.sh [label coresMax partitions]   (cluster must be up and the pilot data on hdfs at /ursa/pilot)
set -euo pipefail
root="$(cd "$(dirname "$0")/.." && pwd)"
h=hdfs://namenode:8020/ursa
run_config() { # label coresMax partitions
  for r in 1 2 3; do
    bash "$root/scripts/submit.sh" --conf spark.cores.max="$2" --conf spark.executor.cores=2 \
      ca.uwaterloo.ursa.index.BuildIndex --input $h/pilot --output $h/idx-scale --strategy streaming --partitions "$3" >/dev/null 2>&1
    app=$(ls -t "$root"/data/eventlog | head -1)
    secs=$(docker exec compose-namenode-1 hdfs dfs -cat /ursa/idx-scale/build-metrics.json | grep -o '"buildSeconds":[0-9.]*' | cut -d: -f2)
    printf '%s\t%s\t%s\t%s\t%s\t%s\n' "$1" "$2" "$3" "$r" "$app" "$secs" >> "$root/data/scaling.tsv"
  done
}
if [ $# -ge 3 ]; then
  run_config "$@" # label coresMax partitions, to rerun one config
  exit 0
fi
run_config 1w-2c-p4 2 4
run_config 2w-4c-p4 4 4
run_config 2w-4c-p8 4 8
run_config 2w-4c-p16 4 16
