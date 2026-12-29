#!/usr/bin/env bash
# indexes one local folder of java or scala in spark local mode and serves ursa on it, on this machine only
# usage: scripts/ursa open <folder>    env: PORT (default 8080), JAVA_OPTS for the server
# the corpus and index live in a temp directory that is deleted on exit
set -euo pipefail
unset CDPATH
root="$(cd "$(dirname "$0")/.." && pwd)"
usage="usage: ursa open <folder>"

die() {
  echo "ursa: $1" >&2
  exit "${2:-1}"
}

# true when something on this machine already accepts connections on the port
port_in_use() {
  (exec 3<> "/dev/tcp/127.0.0.1/$1") 2> /dev/null
}

check_port() {
  if port_in_use "$port"; then
    die "port $port is already in use, stop what is using it or set PORT to another one"
  fi
}

# each child gets its own process group, so stopping it also stops what it started (maven on a first run)
set -m
child=""
work=""

cleanup() {
  trap '' INT TERM HUP
  if [ -n "$child" ]; then
    kill -TERM -- "-$child" 2> /dev/null || true
    wait "$child" 2> /dev/null || true
  fi
  if [ -n "$work" ]; then
    rm -rf "$work"
  fi
}

# runs a command in the background and waits, so a signal is handled while it runs
run_child() {
  "$@" < /dev/null &
  child=$!
  local status=0
  wait "$child" || status=$?
  child=""
  return "$status"
}

# runs one batch job, with its output in a log that is shown only when it fails
run_job() {
  local class="ca.uwaterloo.ursa.$1" log="$work/job.log"
  shift
  if ! run_child bash "$root/scripts/run-local.sh" "$class" "$@" > "$log" 2>&1; then
    # the error lines name the cause; a log without any is shown by its end
    grep -m 3 -E "Exception|ERROR" "$log" >&2 || tail -n 15 "$log" >&2
    die "indexing failed in $class"
  fi
}

if [ "${1:-}" = "--help" ] || [ "${1:-}" = "-h" ]; then
  echo "$usage"
  echo "Indexes the Java and Scala files of a folder and serves Ursa on it at 127.0.0.1 (PORT, default 8080)."
  exit 0
fi
[ $# -eq 1 ] || die "$usage" 2
[ -d "$1" ] || die "not a folder: $1" 2
[ -r "$1" ] && [ -x "$1" ] || die "cannot read the folder: $1" 2
folder="$(cd -- "$1" && pwd)"
[ "$folder" != "/" ] || die "choose a project folder, not /" 2
port="${PORT:-8080}"
if ! [[ "$port" =~ ^[0-9]{1,5}$ ]] || ((10#$port < 1 || 10#$port > 65535)); then
  die "PORT must be a number from 1 to 65535, not $port" 2
fi
check_port

trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM
trap 'exit 129' HUP
work="$(mktemp -d "${TMPDIR:-/tmp}/ursa-open.XXXXXX")"

# the code stays here: spark runs in this process, listens on loopback and keeps its scratch files in the temp directory
export SPARK_MASTER="local[*]" SPARK_LOCAL_IP=127.0.0.1 SPARK_LOCAL_DIRS="$work/spark"
# run-local.sh may call maven, which needs the ursa root
cd "$root"

echo "Indexing $folder (a first run may download build dependencies)..."
run_job corpus.CorpusBuilder --input "$folder" --output "$work/corpus" --stats "$work/corpus-stats.json" --single-repo
files="$(sed -n 's/.*"filesKept": \([0-9]*\).*/\1/p' "$work/corpus-stats.json")"
unreadable="$(sed -n 's/.*"unreadable": \([0-9]*\).*/\1/p' "$work/corpus-stats.json")"
[ -z "$unreadable" ] || echo "Skipped files that could not be read: $unreadable"
[ "$files" != "0" ] || die "no Java or Scala files found to index in $folder"
run_job index.BuildIndex --input "$work/corpus" --output "$work/index"

check_port
echo "Indexed $files Java and Scala files. Ursa is at http://127.0.0.1:$port (Ctrl-C to stop)."
export HOST=127.0.0.1 PORT="$port" URSA_INDEX_DIR="$work/index" URSA_OWN_FOLDER=true
run_child sh "$root/scripts/start-server.sh"
