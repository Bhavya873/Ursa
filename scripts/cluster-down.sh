#!/usr/bin/env bash
# stops the cluster; pass -v to also delete the hdfs volumes
# usage: scripts/cluster-down.sh [-v]
set -euo pipefail
root="$(cd "$(dirname "$0")/.." && pwd)"
docker-compose -f "$root/infra/compose/docker-compose.yml" down "$@"
