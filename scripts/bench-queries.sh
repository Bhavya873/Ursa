#!/bin/sh
# in-process query latency benchmark on the built server jar (jdk from lib-java.sh)
# usage: scripts/bench-queries.sh <index-dir> <output.json> [label] [extra QueryBench options]
set -eu
here=$(cd "$(dirname "$0")" && pwd)
index=${1:?index dir}
output=${2:?output json path}
label=${3:-bench}
shift $(( $# < 3 ? $# : 3 ))
. "$here/lib-java.sh"
exec "$java_bin" -Xmx1g -cp "$here/../ursa-server/target/ursa-server-1.0.jar" \
  ca.uwaterloo.ursa.server.QueryBench --index "$index" --output "$output" --label "$label" "$@"
