#!/usr/bin/env bash
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
JAVA_HOME="${JAVA_HOME:-/usr/lib/jvm/java-21-openjdk-amd64}"
SQLITE_JAR="${SQLITE_JAR:-/home/user/.m2/repository/org/xerial/sqlite-jdbc/3.53.0.0/sqlite-jdbc-3.53.0.0.jar}"
YAML_JAR="${YAML_JAR:-/home/user/.m2/repository/org/yaml/snakeyaml/2.2/snakeyaml-2.2.jar}"
SLF4J_JAR="${SLF4J_JAR:-/home/user/.m2/repository/org/slf4j/slf4j-api/2.0.17/slf4j-api-2.0.17.jar}"
OUT="$(mktemp -d "${TMPDIR:-/tmp}/domexchange-tests.XXXXXX")"
CP="$SQLITE_JAR:$YAML_JAR:$SLF4J_JAR"
"$JAVA_HOME/bin/javac" --release 21 -encoding UTF-8 -cp "$CP" -d "$OUT" "$ROOT/src/main/java/net/domcraft/exchange/"{Catalog,Ledger,ExchangeEngine,StoragePlanner,SavedInventoryProof,ConfirmedWalletAdapter,ReceiptExchange}.java "$ROOT/tests/ExchangeTest.java"
"$JAVA_HOME/bin/java" -ea -cp "$OUT:$CP" net.domcraft.exchange.ExchangeTest "$ROOT"

"$JAVA_HOME/bin/javac" --release 21 -encoding UTF-8 -cp "$OUT:$CP" -d "$OUT" "$ROOT/tests/ReceiptF1CallerTest.java"
"$JAVA_HOME/bin/java" -ea -cp "$OUT:$CP" net.domcraft.exchange.ReceiptF1CallerTest
