# Deploy to Railway

Steps you do yourself (nothing here has been run for you: no GitHub repo, release or Railway project exists yet).

## 1. Publish the repo and the demo index

```bash
# from the repo root, with gh logged in
gh repo create ursa --public --source . --push
gh release create demo-index-v1 path/to/ursa-demo-index.tar.gz \
  --title "Ursa demo index v1" --notes "40-repo demo index."
```

The release must be public: the Docker build downloads the asset with plain `curl`, no credentials. The asset URL is
`https://github.com/<owner>/ursa/releases/download/demo-index-v1/ursa-demo-index.tar.gz`.
The tarball is made by `scripts/package-demo-index.sh` (see the README, "Demo index").

## 2. Railway (web UI)

1. New Project, Deploy from GitHub, pick the repo. Railway reads `railway.toml` and builds the `Dockerfile`.
2. Service Variables:
   - `INDEX_URL` = the release asset URL above (required: the image build fails if it is empty, because the server cannot start without an index).
   - `URSA_TRUST_PROXY` = `true`. Without it the server rate-limits by the socket address, which behind Railway's proxy is the proxy itself, so all visitors would share one bucket of 120 requests per minute (the default of `URSA_RATE_PER_MIN`; one UI search makes up to 3 requests). This is a deploy-time inference from `QueryServer.clientIp`; it was not tested on Railway.
   - Optional: `JAVA_OPTS` (default `-Xmx384m`).
3. Settings, Networking, Generate Domain. Railway sets `PORT`; the healthcheck is `GET /api/health`.
4. Check the memory limit of the Railway plan at deploy time and keep the heap below it. Do not rely on any figure quoted elsewhere; read it from the Railway dashboard.

## 3. Local docker test

`scripts/docker-smoke.sh <index-tarball> <label>` does the whole local check and writes `results/docker-local.json`; every number below is read from that file. It starts colima when needed (and stops it afterwards), serves a copy of the tarball over a local HTTP server, builds the image with `INDEX_URL=http://host.lima.internal:<port>/...` (the docker CLI here has no buildx, so the legacy builder is used), runs the container with `-e URSA_RATE_PER_MIN=100000` (so the query run is not rate limited), waits for the healthcheck, checks `/api/health`, `/`, `/how.html`, `/benchmarks.html`, `/api/related?term=cache` and `POST /api/explain`, then runs `eval/queries.txt` against `/api/search` for 3 passes while sampling `docker stats`.

Run on 2026-12-10 with the `corpus-40-repos` index, over HTTP inside Docker on colima, one run (`results/docker-local.json`):

| What | Value |
|---|---|
| Image size, `docker image inspect` (`imageSizeBytes`) | 204,724,393 bytes |
| Image size, `docker images` (`imageDiskUsageDockerImages`) | 667MB |
| Unpacked index size (`indexUnpackedBytes`) | 64,232,652 bytes |
| `/api/health` (`health`) | `numDocs` 21012, `numRepos` 40 |
| Container memory, idle after start (`memoryMiB.idle`) | 335.4 MiB |
| Highest sampled memory (`memoryMiB.maxSampled`, 3 samples) | 380.4 MiB |
| `OutOfMemoryError` in logs (`outOfMemoryErrorsInLogs`) | 0 |
| Server-reported `tookMs`, 153 requests (`serverTookMs`) | p50 18.3 ms, p95 56.3 ms, max 371.2 ms |

The two image sizes measure different things: `docker image inspect` reports the compressed content size on this containerd image store, `docker images` the unpacked disk usage. Memory is `docker stats` sampled about once a second; only 3 samples fit in the query run, so the maximum is not an exact peak RSS. The `tookMs` figures are server-side times from one run in a VM, not a benchmark result.

With the default rate limit the same run would get HTTP 429 after 120 requests from one client IP, which is why the script raises it.

Empty `INDEX_URL`: the server cannot start without an index (`missing stats.json`, then `no postings/part-* files`; the postings are SequenceFiles, so an empty index cannot be faked from the Dockerfile). The Dockerfile fails the build with a message instead of producing an image that crash-loops.
