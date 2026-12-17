#!/usr/bin/env bash
set -euo pipefail
ROOT="$(cd "$(dirname "$0")" && pwd)"
JAVA_HOME="${JAVA_HOME:-/usr/lib/jvm/java-21-openjdk-amd64}"
export JAVA_HOME
LIBS="${LIBS:-$ROOT/../NationSystem/libs}"
SQLITE_JAR="${SQLITE_JAR:-/home/user/.m2/repository/org/xerial/sqlite-jdbc/3.53.0.0/sqlite-jdbc-3.53.0.0.jar}"
YAML_JAR="${YAML_JAR:-/home/user/.m2/repository/org/yaml/snakeyaml/2.2/snakeyaml-2.2.jar}"
SLF4J_JAR="${SLF4J_JAR:-/home/user/.m2/repository/org/slf4j/slf4j-api/2.0.17/slf4j-api-2.0.17.jar}"
GUAVA_JAR="${GUAVA_JAR:-/home/user/.m2/repository/com/google/guava/guava/33.3.1-jre/guava-33.3.1-jre.jar}"
for file in "$SQLITE_JAR" "$YAML_JAR" "$SLF4J_JAR" "$GUAVA_JAR"; do test -f "$file"; done
test -d "$LIBS"
DEST="${OUTPUT_DIR:?Set OUTPUT_DIR to a new candidate directory; shared dist is never overwritten}"
mkdir -p "$DEST"
OUT="$(mktemp -d "$DEST/compile.XXXXXX")"
CP="$LIBS/*:$SQLITE_JAR:$YAML_JAR:$SLF4J_JAR:$GUAVA_JAR"
printf '%s\n' "$CP" > "$OUT/classpath.txt"
find "$ROOT/src/main/java" -name '*.java' -print > "$OUT/sources.txt"
mkdir -p "$OUT/classes"
"$JAVA_HOME/bin/javac" --release 21 -encoding UTF-8 -cp "$CP" -d "$OUT/classes" @"$OUT/sources.txt"
cp -R "$ROOT/src/main/resources/." "$OUT/classes/"
# Bundle existing SQLite driver/native libraries. Paper provides SLF4J/SnakeYAML.
(cd "$OUT/classes" && "$JAVA_HOME/bin/jar" xf "$SQLITE_JAR")
python3 - "$OUT/classes" <<'PY'
from pathlib import Path
import sys
p=Path(sys.argv[1])/'META-INF'
for pattern in ('*.SF','*.RSA','*.DSA','MANIFEST.MF'):
    for f in p.glob(pattern): f.unlink()
for f in (Path(sys.argv[1])/'module-info.class',):
    if f.exists(): f.unlink()
PY
JAR="$DEST/DomExchange-1.0.0.jar"
test ! -e "$JAR"
"$JAVA_HOME/bin/jar" --create --file "$JAR" -C "$OUT/classes" .
printf 'Candidate: %s\n' "$JAR"
sha256sum "$JAR"
