#!/usr/bin/env bash
# scripted check: scripts/ursa open indexes a generated folder, serves it on loopback only and cleans up after itself
# needs the built jars (scripts/mvn.sh -B -q clean package), curl and lsof
# usage: scripts/test-open-folder.sh
set -euo pipefail
root="$(cd "$(dirname "$0")/.." && pwd)"
ursa="$root/scripts/ursa"
work="$(mktemp -d "${TMPDIR:-/tmp}/ursa-open-test.XXXXXX")"
server=""

finish() {
  if [ -n "$server" ]; then
    kill -TERM "$server" 2> /dev/null || true
    wait "$server" 2> /dev/null || true
  fi
  rm -rf "$work"
}
trap finish EXIT

fail() {
  echo "FAIL: $1"
  if [ -f "$work/open.log" ]; then
    cat "$work/open.log"
  fi
  exit 1
}

# the folder name has a space; target/ must not be indexed
folder="$work/my project"
mkdir -p "$folder/src/demo" "$folder/target" "$work/empty" "$work/tmp"
printf '%s\n' 'package demo;' '' 'import com.google.common.base.Splitter;' '' 'class App {' \
  '  Object zebraParts(String text) { return Splitter.on(",").split(text); }' '}' > "$folder/src/demo/App.java"
printf '%s\n' 'package demo' '' 'object Worker {' '  def giraffeCount(items: Seq[String]): Int = items.size' '}' > "$folder/src/demo/Worker.scala"
printf '%s\n' 'class Built { int zebraParts; }' > "$folder/target/Built.java"
printf '%s\n' 'class Locked {}' > "$folder/src/demo/Locked.java"
chmod 000 "$folder/src/demo/Locked.java"
snapshot() { (cd "$folder" && find . -type f -perm -u+r -exec cksum {} + | sort); }
before="$(snapshot)"

listening() { (exec 3<> "/dev/tcp/127.0.0.1/$1") 2> /dev/null; }
port=18000
while listening "$port"; do port=$((port + 1)); done

# the pid and every process under it
tree() {
  echo "$1"
  local pid
  for pid in $(pgrep -P "$1" || true); do tree "$pid"; done
}

# fails on a listener of the command that is not on loopback, and counts the ones seen
listeners=0
check_listeners() {
  local pid address
  for pid in $(tree "$server"); do
    for address in $(lsof -a -p "$pid" -iTCP -sTCP:LISTEN -nP -Fn 2> /dev/null | sed -n 's/^n//p' || true); do
      case "$address" in
        127.0.0.1:* | "[::1]:"* | "[::ffff:127.0.0.1]:"*) listeners=$((listeners + 1)) ;;
        *) fail "listens on $address, which is not this machine only" ;;
      esac
    done
  done
}

# starts the command from outside the repo, with settings it must override
start() {
  set -m
  (cd "$work" && HOST=0.0.0.0 SPARK_MASTER=spark://bogus.invalid:7077 PORT="$port" TMPDIR="$work/tmp" \
    exec "$ursa" open "my project") > "$work/open.log" 2>&1 &
  server=$!
  set +m
}

stop() {
  kill "-$1" "$server"
  local status=0
  wait "$server" || status=$?
  server=""
  [ "$status" = "$2" ] || fail "exit code after $1 was $status, not $2"
  [ -z "$(ls -A "$work/tmp")" ] || fail "temp directory left after $1: $(ls "$work/tmp")"
  ! listening "$port" || fail "still listening after $1"
}

# expects a non zero exit and one line holding the message
refuses() {
  local message="$1" output status=0 temp_before
  shift
  temp_before="$(ls -A "$work/tmp")"
  output="$(TMPDIR="$work/tmp" PORT="$port" "$@" 2>&1)" || status=$?
  [ "$status" != 0 ] || fail "accepted: $*"
  [[ "$output" == *"$message"* ]] || fail "expected '$message', got: $output"
  [[ "$output" != *"Exception in thread"* ]] || fail "stack trace from: $*"
  [ "$(ls -A "$work/tmp")" = "$temp_before" ] || fail "temp directory left by: $*"
}

server_script="$root/scripts/start-server.sh"
refuses "PORT must be a number from 0 to 65535, not eighty" env PORT=eighty sh "$server_script"
refuses "cannot load the index in $work/none" env URSA_INDEX_DIR="$work/none" sh "$server_script"
refuses "missing stats.json" env URSA_INDEX_DIR="$work/empty" sh "$server_script"

refuses "not a folder" "$ursa" open "$work/missing"
refuses "usage: ursa open <folder>" "$ursa" open
refuses "no Java or Scala files found" "$ursa" open "$work/empty"
refuses "PORT must be a number" env PORT=eighty "$ursa" open "$folder"

# ctrl-c while indexing
start
for _ in $(seq 100); do
  [ -z "$(ls -A "$work/tmp")" ] || break
  sleep 0.1
done
sleep 3
stop INT 130

start
for _ in $(seq 600); do
  check_listeners
  curl -sf "http://127.0.0.1:$port/api/health" > "$work/health.json" 2> /dev/null && break
  kill -0 "$server" 2> /dev/null || fail "the command stopped before serving"
  sleep 0.2
done
grep -q '"ownFolder":true' "$work/health.json" || fail "the server never answered as the user's folder"
indexing_listeners=$listeners
check_listeners
[ "$indexing_listeners" -gt 0 ] && [ "$listeners" -gt "$indexing_listeners" ] || fail "no listener was checked"
# root reads everything, so only an ordinary user sees the file skipped
[ -r "$folder/src/demo/Locked.java" ] || grep -q "could not be read: 1$" "$work/open.log" || fail "no note about the unreadable file"
grep -q "Indexed 2 Java and Scala files. Ursa is at http://127.0.0.1:$port " "$work/open.log" || fail "no file count and address"

# sends the start of a request and nothing more; the server must close it, not keep a thread waiting
stalled() {
  local started=$SECONDS line
  exec 3<> "/dev/tcp/127.0.0.1/$port"
  printf '%b' "$1" >&3
  read -r -t 30 line <&3 || true
  exec 3>&-
  [ $((SECONDS - started)) -lt 25 ] || fail "an unfinished request was kept open: $1"
}
stalled 'GET /api/health HTTP/1.1\r\nHost: x\r\n'
stalled 'POST /api/explain HTTP/1.1\r\nHost: x\r\nContent-Length: 100\r\n\r\n'

answer="$(URSA_URL="http://127.0.0.1:$port" "$ursa" search zebraParts)"
[[ "$answer" == *"1 file matches."*"my project src/demo/App.java:6"* ]] || fail "search: $answer"
answer="$(URSA_URL="http://127.0.0.1:$port" "$ursa" search giraffeCount)"
[[ "$answer" == *"my project src/demo/Worker.scala:4"* ]] || fail "scala search: $answer"
answer="$(URSA_URL="http://127.0.0.1:$port" "$ursa" usages Splitter)"
[[ "$answer" == *"com.google.common.base.Splitter: imported by 1 file in 1 repository."*"my project src/demo/App.java:6"* ]] || fail "usages: $answer"

refuses "port $port is already in use" "$ursa" open "$folder"
index="$(dirname "$(find "$work/tmp" -name stats.json)")"
refuses "cannot listen on 127.0.0.1:$port" env HOST=127.0.0.1 URSA_INDEX_DIR="$index" sh "$server_script"
stop TERM 143
[ "$(snapshot)" = "$before" ] || fail "the folder was changed"
echo "ok: ursa open indexes a folder, serves it on loopback only and removes its index"
