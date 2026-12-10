# sourced by the scripts that run java (run-local.sh, measure-index.sh, run-pipeline.sh, bench-queries.sh, mvn.sh)
# picks the jdk once: a JAVA_HOME that holds a java wins; otherwise the first jdk 17 that runs from
#   /usr/libexec/java_home -v 17 (macOS), /opt/homebrew/opt/openjdk@17, /usr/local/opt/openjdk@17; otherwise java on the PATH
# (an arm64 Mac can have an x86 java that does not run, so a candidate must pass java -version)
# sets and exports JAVA_HOME when it found a jdk, and sets java_bin to the command to run
# start-server.sh has its own copy of this logic, because the Docker image copies only that one script
ursa_find_java() {
  java_bin=java
  if [ -n "${JAVA_HOME:-}" ] && [ -x "$JAVA_HOME/bin/java" ]; then
    java_bin="$JAVA_HOME/bin/java"
    return 0
  fi
  local candidate mac_home=""
  if [ -x /usr/libexec/java_home ]; then
    mac_home="$(/usr/libexec/java_home -v 17 2>/dev/null || true)"
  fi
  for candidate in "$mac_home" /opt/homebrew/opt/openjdk@17 /usr/local/opt/openjdk@17; do
    if [ -n "$candidate" ] && [ -x "$candidate/bin/java" ] && "$candidate/bin/java" -version > /dev/null 2>&1; then
      export JAVA_HOME="$candidate"
      java_bin="$candidate/bin/java"
      return 0
    fi
  done
  return 0
}
ursa_find_java
