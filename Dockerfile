# Ursa demo image: Scala query server + static UI + prebuilt demo index.
# Build:  docker build --build-arg INDEX_URL=<release asset .tar.gz> -t ursa .
# Run:    docker run --rm -p 8080:8080 ursa

# ---- build stage: compile and shade the server jar (tests are run in CI/locally, not here)
FROM maven:3.9-eclipse-temurin-17 AS build
WORKDIR /src
COPY pom.xml ./
COPY ursa-common ursa-common
COPY ursa-batch ursa-batch
COPY ursa-server ursa-server
RUN mvn -B -q -pl ursa-server -am package -DskipTests

# ---- runtime stage
FROM eclipse-temurin:17-jre

# url of the demo index tarball (a GitHub Release asset); required, the build fails when it is empty
ARG INDEX_URL=""

RUN useradd --system --uid 10001 --create-home --home-dir /app ursa \
 && mkdir -p /app/index \
 && chown -R ursa:ursa /app

WORKDIR /app
COPY --from=build --chown=ursa:ursa /src/ursa-server/target/ursa-server-1.0.jar /app/ursa-server.jar
COPY --chown=ursa:ursa scripts/start-server.sh /app/start-server.sh

# download and unpack the demo index at build time (public asset, no credentials)
RUN if [ -n "$INDEX_URL" ]; then \
      curl -fsSL "$INDEX_URL" -o /tmp/index.tar.gz \
      && tar -xzf /tmp/index.tar.gz -C /app/index \
      && rm /tmp/index.tar.gz; \
    else \
      echo "INDEX_URL is empty: set it to the demo index tarball URL (the server cannot start without an index)" >&2; \
      exit 1; \
    fi \
 && chown -R ursa:ursa /app/index

ENV PORT=8080 \
    HOST=0.0.0.0 \
    URSA_INDEX_DIR=/app/index \
    URSA_JAR=/app/ursa-server.jar \
    JAVA_OPTS="-Xmx384m"
# JAVA_OPTS is overridable at run time (Railway variable or docker run -e).
# Check the memory limit of your Railway plan at deploy time and size -Xmx below it.

EXPOSE 8080
USER ursa

HEALTHCHECK --interval=30s --timeout=5s --start-period=30s --retries=3 \
  CMD curl -fsS "http://127.0.0.1:${PORT}/api/health" || exit 1

CMD ["/app/start-server.sh"]
