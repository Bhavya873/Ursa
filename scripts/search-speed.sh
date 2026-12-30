#!/usr/bin/env bash
# times search, quoted phrases and usages on an index: builds the server jar, then 3 repeats, each in a fresh jvm
# usage: scripts/search-speed.sh <index-dir> <before|after> [output.json]
# the output (default results/search_speed.json) keeps the section of the other phase
set -euo pipefail
usage="usage: scripts/search-speed.sh <index-dir> <before|after> [output.json]"
if [ $# -lt 2 ] || [ $# -gt 3 ]; then
  echo "$usage" >&2
  exit 2
fi
index=$1
phase=$2
if [ "$phase" != before ] && [ "$phase" != after ]; then
  echo "$usage" >&2
  exit 2
fi
if [ ! -d "$index" ]; then
  echo "index directory not found: $index" >&2
  exit 1
fi
index=$(cd "$index" && pwd)
here=$(cd "$(dirname "$0")" && pwd)
output=${3:-$here/../results/search_speed.json}
case $output in
  /*) ;;
  *) output=$PWD/$output ;;
esac
cd "$here/.."

# the recorded commit has to be the code that is timed
changes=$(git status --porcelain -- pom.xml ursa-common ursa-batch ursa-server eval scripts)
if [ -n "$changes" ]; then
  echo "commit or remove these changes before measuring:" >&2
  echo "$changes" >&2
  exit 1
fi
commit=$(git rev-parse HEAD)
chip=$(sysctl -n machdep.cpu.brand_string 2>/dev/null || true)
if [ -z "$chip" ] && [ -r /proc/cpuinfo ]; then
  chip=$(awk -F': ' '/^model name/ { print $2; exit }' /proc/cpuinfo)
fi
chip=${chip:-$(uname -m)}

scripts/mvn.sh -B -q -pl ursa-server -am package -DskipTests
. scripts/lib-java.sh
for repeat in 1 2 3; do
  "$java_bin" -Xmx1g -cp ursa-server/target/ursa-server-1.0.jar ca.uwaterloo.ursa.server.SearchSpeed \
    --index "$index" --phase "$phase" --repeat "$repeat" --commit "$commit" --chip "$chip" --output "$output"
done
