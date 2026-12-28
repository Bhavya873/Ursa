#!/bin/sh
# scores search on an index against eval/usage-questions with the built server jar (jdk from lib-java.sh)
# usage: scripts/score-usage.sh <index-dir> [extra UsageEval options]
set -eu
here=$(cd "$(dirname "$0")" && pwd)
index=${1:?index dir}
shift
. "$here/lib-java.sh"
exec "$java_bin" -Xmx1g -cp "$here/../ursa-server/target/ursa-server-1.0.jar" \
  ca.uwaterloo.ursa.server.UsageEval --index "$index" \
  --questions "$here/../eval/usage-questions/questions.json" "$@"
