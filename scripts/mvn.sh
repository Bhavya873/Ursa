#!/usr/bin/env bash
# runs maven with a jdk 17: JAVA_HOME if set, else the one scripts/lib-java.sh finds (on this mac the system
# temurin 17 is x86_64 and does not run, lib-java.sh skips it and takes the arm64 homebrew one)
# usage: scripts/mvn.sh -B -q clean package
# shellcheck source=lib-java.sh
. "$(cd "$(dirname "$0")" && pwd)/lib-java.sh"
if [ -n "${JAVA_HOME:-}" ]; then
  export PATH="$JAVA_HOME/bin:$PATH"
fi
exec mvn "$@"
