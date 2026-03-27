# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## Overview

Chorreador is a Spring-aware AI context engine. It parses Spring Boot Java codebases, builds a queryable dependency graph in KuzuDB, and exposes it via an MCP server for AI agents to navigate. Two components communicate through a shared KuzuDB file:

- **Ingestion Engine** (`ingestion/`) — Kotlin/Gradle, parses `.java` files with JavaParser, writes graph to KuzuDB
- **MCP Server** (`mcp/`) — TypeScript/Node.js, reads graph via KuzuDB bindings, exposes 4 MCP tools

The `sample-app/` is a synthetic Spring Boot project used for testing the pipeline end-to-end.

## Commands

### Build

```bash
make build-ingestion      # Compile ingestion JAR (Gradle)
make build-mcp            # npm install + TypeScript compile
```

### Run

```bash
make index-sample         # Build ingestion + index sample-app → ./chorreador.kuzu
make watch-sample         # Same but watches for .java file changes
make mcp-dev              # Run MCP server with tsx (no build needed)
make mcp-start            # Build MCP + run with node
```

### Individual component commands

```bash
# Ingestion
cd ingestion && ./gradlew jar
java -jar ingestion/build/libs/chorreador-ingestion-0.1.0-SNAPSHOT.jar <src-dir> --db <db-path> [--watch]

# MCP server
cd mcp && npm install && npm run build
KUZU_DB_PATH=./chorreador.kuzu node dist/index.js
```

There are no test or lint targets yet (M1 stage per SDR).

## Architecture

```
Ingestion Engine (Kotlin)          MCP Server (TypeScript)
  Main → IndexCommand                index.ts (stdio transport)
    → GraphSchema.initialise()         → tools/resolveInjection.ts
    → SourceWalker.walk()              → tools/traceApiFlow.ts
        → SpringAnnotationResolver     → tools/analyzeImpact.ts
    → GraphClient (write)              → tools/findBeans.ts
              ↕                              ↕
         KuzuDB file (chorreador.kuzu)  KuzuClient (read-only)
```

### Graph Data Model

**Nodes:** `Class`, `Interface`, `Method`, `SpringBean`, `ApiEndpoint`

**Edges:** `IMPLEMENTS`, `EXTENDS`, `INJECTS_INTO`, `CALLS`, `ROUTES_TO`, `DEFINED_IN`, `OVERRIDES`, `RETURNS`, `HAS_FIELD`, `CREATES_BEAN`

Schema is defined in `ingestion/src/main/kotlin/dev/chorreador/ingestion/graph/GraphSchema.kt`. The MCP tools execute Cypher queries against this schema.

### Key design decisions

- KuzuDB is embedded (no server process) — ingestion writes, MCP server reads from the same `.kuzu` directory
- `SourceWalker` uses SHA-256 checksums on files to skip unchanged files during re-indexing
- `SpringAnnotationResolver` is a JavaParser `VoidVisitorAdapter` — add new annotation detection here
- MCP server transport is stdio; `KUZU_DB_PATH` env var controls which database it opens (default: `./chorreador.kuzu`)
- All MCP tools return `{ nodes, edges }` JSON structures

## Project Status

M1 (Proof of Concept) per `doc/SDR.md`. Core annotation detection, graph schema, and basic MCP tools are complete. M2 targets full MCP tool suite with richer Cypher queries.
