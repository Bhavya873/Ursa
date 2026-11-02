#!/bin/sh
# the one place that knows how to start the query server (used by the Dockerfile and for local runs).
# env: PORT (default 8080), HOST (default 0.0.0.0), URSA_INDEX_DIR (default ./index), JAVA_OPTS, URSA_JAR
# local run: mvn -B -q -pl ursa-server -am package -DskipTests && URSA_INDEX_DIR=/path/to/index scripts/start-server.sh
set -eu
here=$(cd "$(dirname "$0")" && pwd)
jar=${URSA_JAR:-$here/../ursa-server/target/ursa-server-1.0.jar}
if [ ! -f "$jar" ]; then
  echo "server jar not found: $jar (build it with: mvn -B -q -pl ursa-server -am package -DskipTests)" >&2
  exit 1
fi
export PORT=${PORT:-8080}
export HOST=${HOST:-0.0.0.0}
export URSA_INDEX_DIR=${URSA_INDEX_DIR:-./index}
if [ -z "$(ls -A "$URSA_INDEX_DIR" 2>/dev/null)" ]; then
  echo "warning: index directory $URSA_INDEX_DIR is empty; searches will return no results" >&2
fi
# JAVA_OPTS is intentionally unquoted so several flags split into words
# shellcheck disable=SC2086
exec java ${JAVA_OPTS:--Xmx384m} -cp "$jar" ca.uwaterloo.ursa.server.Main
