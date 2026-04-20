#!/usr/bin/env bash
# chorreador.sh — build the ingestion engine (if needed) and index a Spring Boot project
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
JAR="$SCRIPT_DIR/ingestion/build/libs/chorreador-ingestion-0.1.0-SNAPSHOT.jar"

# ── Help ──────────────────────────────────────────────────────────────────────

usage() {
    cat <<EOF
Usage: $(basename "$0") <src-dir> [options]

Index a Spring Boot project into a local KuzuDB graph for use with the MCP server.

Arguments:
  src-dir           Root source directory to index
                    (e.g. ./src/main/java or /path/to/myapp/src)

Options:
  --db <path>       KuzuDB database path  (default: ./chorreador.kuzu)
  --watch           Keep running and patch the graph on file changes after the
                    initial index
  --rebuild         Force a rebuild of the ingestion JAR before indexing
  -h, --help        Show this help

Examples:
  # Index the local sample app
  $(basename "$0") ./sample-app/src

  # Index a real project into a named database
  $(basename "$0") /path/to/myapp/src --db /path/to/myapp/chorreador.kuzu

  # Index and keep watching for changes
  $(basename "$0") /path/to/myapp/src --db ./myapp.kuzu --watch

  # Force a JAR rebuild first, then index
  $(basename "$0") /path/to/myapp/src --rebuild
EOF
    exit 0
}

# ── Argument parsing ──────────────────────────────────────────────────────────

if [[ $# -lt 1 || "$1" == "-h" || "$1" == "--help" ]]; then
    usage
fi

REBUILD=false
JAR_ARGS=()

for arg in "$@"; do
    case "$arg" in
        --rebuild) REBUILD=true ;;
        -h|--help) usage ;;
        *) JAR_ARGS+=("$arg") ;;
    esac
done

SRC_DIR="${JAR_ARGS[0]}"

# ── Pre-flight checks ─────────────────────────────────────────────────────────

if ! command -v java &>/dev/null; then
    echo "error: java not found — Java 21 is required" >&2
    exit 1
fi

JAVA_VERSION=$(java -version 2>&1 | awk -F'"' '/version/ {print $2}' | cut -d'.' -f1)
if [[ "$JAVA_VERSION" -lt 21 ]]; then
    echo "error: Java 21+ required (found Java $JAVA_VERSION)" >&2
    exit 1
fi

if [[ ! -d "$SRC_DIR" ]]; then
    echo "error: source directory not found: $SRC_DIR" >&2
    exit 1
fi

# ── Build ─────────────────────────────────────────────────────────────────────

if [[ "$REBUILD" == true || ! -f "$JAR" ]]; then
    echo "→ Building ingestion engine..."
    (cd "$SCRIPT_DIR/ingestion" && ./gradlew jar --quiet)
    echo "→ Build complete."
else
    echo "→ Using existing JAR (pass --rebuild to recompile)"
fi

# ── Index ─────────────────────────────────────────────────────────────────────

echo "→ Indexing $SRC_DIR..."
java -jar "$JAR" "${JAR_ARGS[@]}"
