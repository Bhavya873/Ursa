# Log

What was actually run and observed. Numbers here come from real runs.

## 2026-11-02: phase 1, cluster and corpus step

### Images
- `apache/hadoop:3.3.6`: `docker manifest inspect` shows only `linux/amd64`. It runs under qemu emulation on this arm64 Mac (`platform: linux/amd64` in the compose file). Slow but works: namenode UI up in about 1 minute, datanodes in 2 to 6 minutes.
- `apache/spark:3.5.6-java17`: exists, multi-arch (arm64 native). Pulled and used.
- No credentials, no paid services.

### Cluster (verified live)
- `scripts/cluster-up.sh` brought up 1 namenode, 2 datanodes, 1 Spark master, 2 Spark workers (2 cores, 2 GB each) from `infra/compose/docker-compose.yml`.
- `curl localhost:8080/json/` listed two workers with `"state" : "ALIVE"` (172.18.0.6 and 172.18.0.7). Note: `/json` without the trailing slash returns an empty reply, use `/json/`.
- Namenode JMX at `localhost:9870/jmx` reported `NumLiveDataNodes` 2.
- Smoke job `ca.uwaterloo.ursa.corpus.ClusterSmoke` through `scripts/submit.sh` (client mode, driver in the master container): 40 lines written to `hdfs://namenode:8020/ursa/smoke` from 8 tasks and read back, 20 lines per host (`spark-worker1`, `spark-worker2`), total 40.
- `CorpusBuilder` also ran on the cluster over 2 small clones (`JakeWharton/timber`, `scopt/scopt`): 100 files seen, 33 kept, 66 dropped as other extension, 1 duplicate. Parquet written to HDFS (`corpus.parquet`, `repos.parquet`). This is a plumbing check, not a corpus result; the stats file was deleted.
- `scripts/cluster-down.sh -v` removed containers, network and volumes.

### Problems hit
- `docker compose` plugin is not installed; the standalone `docker-compose` (5.1.4) is used.
- Named volumes for HDFS dirs failed (the image runs as user `hadoop`, uid 1000, data dir `/tmp/hadoop-hadoop`). HDFS storage is now ephemeral inside the containers.
- One datanode spun at 200% CPU for 7 minutes under emulation with no log output; `docker restart` fixed it. Expect this flakiness on first start. `cluster-up.sh` waits up to 10 minutes.
- HDFS files show replication 3 because the Spark client has no `dfs.replication`; only 2 datanodes exist, so blocks are under-replicated until the client setting is added (not fixed yet).

### Clone script
- `scripts/clone.sh` tested on 2 repos only (`JakeWharton/timber`, `scopt/scopt`) with 2 jobs: both cloned, second run skipped both. The full `eval/repos.txt` (180 entries) was not cloned. Licences in that list are from memory; entries ending in `?` need a check.

### Tests
- `scripts/mvn.sh -B -q -pl ursa-batch -am test`: 5 tests passed (skip rules, licence detection, sha-256, corpus job on a temp directory in Spark local mode, existing smoke).
