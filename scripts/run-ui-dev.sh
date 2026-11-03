#!/bin/sh
# dev helper: serve the built jar on port 8098 against the pilot index (override with URSA_INDEX_DIR as first arg)
set -eu
here=$(cd "$(dirname "$0")" && pwd)
export PORT=8098 HOST=127.0.0.1 URSA_RATE_PER_MIN=600 URSA_INDEX_DIR=${1:-/Users/bhavyamodi/Developer/ursa/data/pilot-index}
exec /opt/homebrew/opt/openjdk@17/bin/java -Xmx1g -cp "$here/../ursa-server/target/ursa-server-1.0.jar" ca.uwaterloo.ursa.server.Main
