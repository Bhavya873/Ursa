#!/bin/sh
# dev helper: serve the UI on port 8097 against an index dir (default /tmp/ursa-idx), for checking the Results tab
set -eu
here=$(cd "$(dirname "$0")" && pwd)
export PORT=8097 HOST=127.0.0.1 URSA_INDEX_DIR=${1:-/tmp/ursa-idx}
exec /opt/homebrew/opt/openjdk@17/bin/java -Xmx384m -cp "$here/../ursa-server/target/ursa-server-1.0.jar" ca.uwaterloo.ursa.server.Main
