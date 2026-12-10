#!/usr/bin/env bash
# builds the demo image from a local index tarball, runs it, exercises the HTTP API and writes results/docker-local.json
# usage: scripts/docker-smoke.sh <index-tarball> <label> [output.json]
# needs colima (started here when it is not running and stopped at the end), docker, curl, jq, python3
# the tarball is served from a local http server; the colima VM reaches the host as host.lima.internal
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
root=$(cd "$here/.." && pwd)
tarball=${1:?index tarball path}
label=${2:?label}
output=${3:-$root/results/docker-local.json}
port=${HTTP_PORT:-8999}
app_port=${APP_PORT:-18080}
name=ursa-smoke
img=ursa:smoke
queries=$root/eval/queries.txt

[ -f "$tarball" ] || { echo "no such tarball: $tarball" >&2; exit 1; }
work=$(mktemp -d)
http_pid=""
stats_pid=""
started_colima=0

cleanup() {
  if [ -n "$stats_pid" ]; then kill "$stats_pid" 2>/dev/null || true; fi
  if [ -n "$http_pid" ]; then kill "$http_pid" 2>/dev/null || true; fi
  docker rm -f "$name" >/dev/null 2>&1 || true
  rm -rf "$work"
  if [ "$started_colima" = 1 ]; then colima stop || true; fi
}
trap cleanup EXIT

if ! colima status >/dev/null 2>&1; then
  colima start --cpu 4 --memory 8 --disk 40
  started_colima=1
fi

# serve a copy of the tarball so the build needs no network access beyond the host
mkdir "$work/www"
cp "$tarball" "$work/www/ursa-demo-index.tar.gz"
( cd "$work/www" && exec python3 -m http.server "$port" --bind 0.0.0.0 >/dev/null 2>&1 ) &
http_pid=$!
sleep 1

echo "building image"
docker build --build-arg "INDEX_URL=http://host.lima.internal:$port/ursa-demo-index.tar.gz" -t "$img" "$root" >"$work/build.log" 2>&1 \
  || { tail -30 "$work/build.log" >&2; exit 1; }
# inspect Size is the compressed content size on this containerd store; `docker images` shows the unpacked disk usage
image_bytes=$(docker image inspect "$img" --format '{{.Size}}')
image_disk=$(docker images "$img" --format '{{.Size}}')
# bytes of the unpacked index (sum of file sizes in the tarball), to read the image size against
index_bytes=$(tar -tzvf "$tarball" | awk '{s+=$5} END {print s+0}')

docker rm -f "$name" >/dev/null 2>&1 || true
docker run -d --name "$name" -p "$app_port:8080" -e URSA_RATE_PER_MIN=100000 "$img" >/dev/null
base=http://127.0.0.1:$app_port

echo "waiting for healthy"
healthy=0
for _ in $(seq 1 120); do
  s=$(docker inspect --format '{{.State.Health.Status}}' "$name" 2>/dev/null || echo none)
  if [ "$s" = healthy ]; then healthy=1; break; fi
  sleep 2
done
if [ "$healthy" != 1 ]; then docker logs "$name" 2>&1 | tail -30 >&2; echo "container not healthy" >&2; exit 1; fi

# "335.2MiB / 7.7GiB" -> MiB
mem_mib() {
  docker stats --no-stream --format '{{.MemUsage}}' "$name" | awk '{v=$1; if (v ~ /GiB$/) {sub(/GiB/,"",v); print v*1024} else if (v ~ /MiB$/) {sub(/MiB/,"",v); print v+0} else if (v ~ /KiB$/) {sub(/KiB/,"",v); print v/1024} else print v}'
}
idle_mib=$(mem_mib)

echo "checking endpoints"
curl -fsS "$base/api/health" >"$work/health.json"
for p in / /how.html /benchmarks.html "/api/related?term=cache"; do
  code=$(curl -s -o /dev/null -w '%{http_code}' "$base$p")
  if [ "$code" != 200 ]; then echo "GET $p -> $code" >&2; exit 1; fi
done
code=$(curl -s -o /dev/null -w '%{http_code}' -X POST --data-binary 'int cacheSize = 10;' "$base/api/explain")
if [ "$code" != 200 ]; then echo "POST /api/explain -> $code" >&2; exit 1; fi

# sample docker stats about once a second while the queries run
: >"$work/mem.txt"
( while true; do mem_mib >>"$work/mem.txt"; sleep 1; done ) &
stats_pid=$!

echo "running queries"
: >"$work/took.txt"
for pass in 1 2 3; do
  grep -v '^#' "$queries" | grep -v '^[[:space:]]*$' | while IFS= read -r q; do
    curl -fsS -G --data-urlencode "q=$q" "$base/api/search" | jq -r '.tookMs' >>"$work/took.txt"
  done
done
kill "$stats_pid" 2>/dev/null || true
stats_pid=""

sort -g "$work/took.txt" >"$work/took.sorted"
n=$(wc -l <"$work/took.sorted" | tr -d ' ')
# nearest-rank style percentile on the sorted list
pct() { awk -v p="$1" -v n="$n" '{a[NR]=$1} END {i=int(p*(n-1)+0.5)+1; print a[i]}' "$work/took.sorted"; }
p50=$(pct 0.50)
p95=$(pct 0.95)
pmax=$(tail -1 "$work/took.sorted")
max_mib=$(sort -g "$work/mem.txt" | tail -1)
samples=$(grep -c . "$work/mem.txt" || true)
oom=$(docker logs "$name" 2>&1 | grep -c OutOfMemoryError || true)

mkdir -p "$(dirname "$output")"
jq -n \
  --arg label "$label" --arg date "$(date +%F)" \
  --arg imageDisk "$image_disk" --argjson imageBytes "$image_bytes" --argjson indexBytes "$index_bytes" \
  --slurpfile health "$work/health.json" \
  --argjson idle "$idle_mib" --argjson maxm "$max_mib" --argjson samples "$samples" \
  --argjson queries "$n" --argjson p50 "$p50" --argjson p95 "$p95" --argjson pmax "$pmax" --argjson oom "$oom" \
  '{input: $label, date: $date, imageSizeBytes: $imageBytes, imageDiskUsageDockerImages: $imageDisk, indexUnpackedBytes: $indexBytes,
    health: {numDocs: $health[0].numDocs, numRepos: $health[0].numRepos},
    memoryMiB: {idle: $idle, maxSampled: $maxm, samples: $samples},
    serverTookMs: {queries: $queries, passes: 3, p50: $p50, p95: $p95, max: $pmax},
    outOfMemoryErrorsInLogs: $oom,
    note: "over HTTP inside Docker on colima, one run"}' >"$output"
echo "wrote $output"
