# Decisions

One entry per non-obvious choice: date, choice, alternatives, reason.

## 2026-11-02: no Bespin dependency; declare dependencies explicitly
- **Choice:** Maven dependencies declared explicitly in the parent `pom.xml`: Spark 3.5.6 (Scala 2.12), Hadoop 3.3.6, Scallop 6.0.1, args4j 2.33, `tl.lin:lintools-datatypes` 1.1.1, ScalaTest 3.2.19.
- **Alternatives:** keep `io.bespin:bespin:1.0.6` as the course does.
- **Reason:** `io.bespin:bespin:1.0.6` is not on Maven Central (latest there is 1.0.4, Scala 2.11), so the course `pom.xml` cannot build outside the course environment. Verified: `mvn dependency:tree` on the course project left bespin unresolved (`bespin-1.0.6.pom.lastUpdated`, HTTP 404). Bespin only supplied Spark, Hadoop, Scallop, args4j and the `tl.lin` data types, all available on Central. The Bespin `Tokenizer` is replaced by our own code-aware tokenizer in `ursa-common`.
- Scala 2.12.20, Maven and Java 1.8 target stay as in the course.

## 2026-11-02: scala-maven-plugin instead of maven-scala-plugin
- **Choice:** `net.alchim31.maven:scala-maven-plugin` 4.9.2 and `scalatest-maven-plugin` 2.2.0.
- **Alternatives:** the course's `org.scala-tools:maven-scala-plugin` 2.15.2.
- **Reason:** the 2.15.2 plugin is unmaintained and unreliable on Java 17. Scala sources live in `src/main/scala` (course keeps them under `src/main/java`); Java MapReduce sources stay in `src/main/java`. Shade plugin filters copied from the course pom.

## 2026-11-02: arm64 JDK 17 via Homebrew, wrapper script
- **Choice:** `brew install openjdk@17 maven`; all Maven calls go through `scripts/mvn.sh`, which sets `JAVA_HOME` to the arm64 JDK.
- **Reason:** the system Temurin 17 at `/Library/Java/JavaVirtualMachines/temurin-17.jdk` is x86_64 and fails with "Bad CPU type in executable" on this arm64 Mac. Bytecode target stays 1.8 (the course setting); the runtime is JDK 17 (Spark 3.5 supports it with `--add-opens` flags, set in the parent pom `test.argLine`).

## 2026-11-02: Colima for Docker
- **Choice:** `colima start --cpu 4 --memory 8 --disk 40`.
- **Reason:** Docker CLI was installed but no daemon was running. Scaling numbers are therefore single host, shared cores, and are labelled that way.

## 2026-11-02: scope (see PLAN.md)
Java and Scala corpus only; no Kafka, streaming, delta merge or YARN; MapReduce runs on Hadoop's local runner against HDFS; index format is A3's (VLong gap + VInt tf, SequenceFile); curated repo list with no GitHub API.

## 2026-11-12: search-first single-page UI, plain HTML/CSS/JS, strict CSP
- **Choice:** the landing page (`/`, `ursa-server/src/main/resources/ui/index.html`) is one search box with example buttons, results, and an "Add a searchable example" flow. It is plain HTML, one stylesheet and ES modules with no framework, no build step and no CDN. The server sends `default-src 'self'; style-src 'self'; script-src 'self'; img-src 'self' data:` (`QueryServer.scala:286`). The DOM is built with `createElement` and `textContent`; no inline scripts or styles.
- **Alternatives:** a tabbed developer console as the landing page (the earlier UI, now at `/explorer.html`); a JS framework with a bundler.
- **Reason:** the story is "search existing code, add something new, find it moments later", and the engineering should be revealed only on request (`UI.md`, Goal). A strict CSP with no third-party origins keeps the public page's attack surface small. Verified in Chrome at 1000, 420, 320 and 160 px wide.

## 2026-11-12: temporary in-memory demo overlay (`URSA_DEMO_OVERLAY`)
- **Choice:** `POST /api/demo/add` adds a synthetic example file to an in-memory overlay that every search checks together with the read-only index. Capped at 50 documents (oldest dropped first), names validated against `^[A-Za-z][A-Za-z0-9_]{2,40}$`, duplicate names return 409. The overlay is per process and is lost on restart. `URSA_DEMO_OVERLAY=false` turns the endpoints off (404).
- **Alternatives:** write the example into the index on disk; re-run the Spark pipeline per add; Kafka or delta segments for live updates.
- **Reason:** the "find it moments later" demo needs a visible live update without re-running the batch pipeline. Overlay documents are never written to disk, so the base index and `results/` stay unchanged. The UI labels it "Temporary example. It is removed when the server restarts." and does not call it incremental indexing. BM25 `N` and `avgDocLen` come from the base index only (`docs/server.md`, Demo overlay).

## 2026-11-12: Railway deploy deferred pending full-corpus approval
- **Choice:** no public deployment yet. The Railway deploy and the full-corpus demo index are both waiting on the user's approval and a GitHub repo.
- **Alternatives:** deploy the 9-repo pilot index now.
- **Reason:** the public demo would present the pilot subset (5,433 files, 9 repos) as the product; the full-corpus run is not done, and deploying needs a cloud provisioning decision the project rules keep with the user. The server already has the deploy-facing settings (`PORT`, `HOST`, `URSA_TRUST_PROXY`, rate limit, body and timeout caps) so the deploy is a configuration step once approved.

## 2026-11-12: explorer page kept as a secondary page, restyled to match the landing page
- **Choice:** the earlier tabbed Search / Pipeline Explorer / Results UI stays at `/explorer.html` (`explorer.js`, `explorer.css`), linked from the landing page footer, with `/explorer.html#results` opening its Results tab. Its styling is brought in line with the landing page.
- **Alternatives:** delete it; keep it as the landing page; keep its old styling untouched.
- **Reason:** the existing tabbed pages are kept, not deleted, and the "How it works" walkthrough links to them (`UI.md`, "Where the rest of the work lives"). Keeping the landing page to one search box means the Pipeline Explorer and Results pages are reached from the footer, not from the front page.
