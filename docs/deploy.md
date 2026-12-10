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
   - `URSA_TRUST_PROXY` = `true`. Without it the server rate-limits by the socket address, which behind Railway's proxy is the proxy itself, so all visitors would share one bucket of 30 requests per minute. This is a deploy-time inference from `QueryServer.clientIp`; it was not tested on Railway.
   - Optional: `JAVA_OPTS` (default `-Xmx384m`).
3. Settings, Networking, Generate Domain. Railway sets `PORT`; the healthcheck is `GET /api/health`.
4. Check the memory limit of the Railway plan at deploy time and keep the heap below it. Do not rely on any figure quoted elsewhere; read it from the Railway dashboard.

## 3. Local test that was run (before any of the above)

Environment: colima VM (4 CPU, 8 GB), Docker 29.5.2, legacy builder. The tarball was copied to a temp dir and served from the host so the build needed no GitHub:

```bash
cd <temp dir containing ursa-demo-index.tar.gz> && python3 -m http.server 8999 --bind 0.0.0.0 &
docker build --build-arg INDEX_URL=http://host.lima.internal:8999/ursa-demo-index.tar.gz -t ursa:local .
docker run -d --name ursa-t -p 8080:8080 -e URSA_RATE_PER_MIN=100000 ursa:local
docker stats --no-stream ursa-t
```

`host.lima.internal` is how a colima build reaches the host. `URSA_RATE_PER_MIN=100000` was set only for the query run, because the default of 30 per minute per client answers HTTP 429 after 30 requests.

Measured (one run, 2026-12-10):

| What | Value |
|---|---|
| Image size (`docker images`) | 667 MB (with the 21,012-doc index; 558 MB without an index) |
| Build context sent to the daemon | 548 kB |
| `/api/health` | `numDocs` 21012, `numRepos` 40, `numTerms` 364609, status ok |
| Container healthcheck | healthy |
| Container memory, idle after start (`docker stats`) | 335.2 MiB |
| Container memory after 153 searches | 385.6 MiB (highest sampled during the run: 388.3 MiB) |
| `OutOfMemoryError` in logs | none; `-Xmx384m` was enough for this index |
| Server-reported `tookMs`, 51 queries from `eval/queries.txt` x 3 passes, over HTTP inside Docker on colima | p50 21.4 ms, p95 61.0 ms, max 416.8 ms (first-pass p50 21.9, third-pass p50 20.5) |

Memory is `docker stats` sampled about once a second, not an exact peak RSS. The `tookMs` figures are server-side times from one run in a VM, not a benchmark result; the numbers in `results/` are the ones to publish.

Also checked and answering 200: `/`, `/?q=rate+limiter`, `/how.html`, `/benchmarks.html`, `/api/results`, `/api/search?q=rate+limiter` (8 hits), `/api/related?term=cache`, `POST /api/explain` (plain-text body), and `POST /api/demo/add` with `{"name":"myUniqueFunction"}` followed by a search that found `demo/myUniqueFunction.java`.

Empty `INDEX_URL`: the server cannot start without an index (`missing stats.json`, then `no postings/part-* files`; the postings are SequenceFiles, so an empty index cannot be faked from the Dockerfile). The Dockerfile now fails the build with a message instead of producing an image that crash-loops.
