#!/bin/sh
set -eu
if [ -z "${JAVA_HOME:-}" ] && [ -x "$HOME/.local/jdks/oracle-jdk-25/bin/java" ]; then
  JAVA_HOME="$HOME/.local/jdks/oracle-jdk-25"
  export JAVA_HOME
fi
if [ -n "${JAVA_HOME:-}" ]; then PATH="$JAVA_HOME/bin:$PATH"; export PATH; fi
PROJECT_DIR=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
exec mvn -gs "$PROJECT_DIR/.mvn/settings.xml" -s "$PROJECT_DIR/.mvn/settings.xml" "-Dmaven.repo.local=$HOME/.m2/repository" -f "$PROJECT_DIR/pom.xml" "$@"
