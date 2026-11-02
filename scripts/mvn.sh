#!/usr/bin/env bash
# runs maven with the arm64 jdk 17 (the system temurin 17 is x86_64 and does not run on this mac)
# usage: scripts/mvn.sh -B -q clean package
if [ -z "$JAVA_HOME" ] && [ -d /opt/homebrew/opt/openjdk@17 ]; then
  export JAVA_HOME=/opt/homebrew/opt/openjdk@17
fi
if [ -n "$JAVA_HOME" ]; then
  export PATH="$JAVA_HOME/bin:$PATH"
fi
exec mvn "$@"
