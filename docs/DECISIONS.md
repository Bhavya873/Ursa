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
