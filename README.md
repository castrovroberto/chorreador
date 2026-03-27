# Chorreador

A local, offline tool that emulates the Spring IoC container's resolution logic at index time, storing the result in a queryable graph so AI agents can reason about Spring Boot codebases correctly.

Static text search (grep, LSP, embeddings) fails on Spring Boot projects because the framework resolves dependencies, routes, and beans at runtime via classpath scanning and reflection. Chorreador parses your source code, resolves Spring annotations, and exposes the result via an MCP server for Claude, Cursor, and other MCP-compatible agents.

## How it works

Two processes share an embedded KuzuDB graph database:

1. **Ingestion Engine** (Kotlin) — walks your `.java` source files, parses them with JavaParser, resolves Spring annotations (`@Service`, `@Autowired`, `@GetMapping`, etc.), and writes a dependency graph to a local `.kuzu` database.
2. **MCP Server** (TypeScript) — reads that graph and exposes MCP tools that AI agents can call to navigate your codebase.

All processing runs locally. No source code leaves your machine.

## Prerequisites

- Java 21+
- Node.js 18+

## Quick start

```bash
# Build both components
make build-ingestion
make build-mcp

# Index your Spring Boot project
java -jar ingestion/build/libs/chorreador-ingestion-0.1.0-SNAPSHOT.jar <src-dir> --db ./chorreador.kuzu

# Start the MCP server
KUZU_DB_PATH=./chorreador.kuzu node mcp/dist/index.js
```

Or use the Makefile shortcuts against the included sample app:

```bash
make index-sample    # Index sample-app/ → ./chorreador.kuzu
make mcp-dev         # Start MCP server (dev mode, no build needed)
```

To watch for file changes and keep the graph up to date:

```bash
make watch-sample
```

## MCP tools

The MCP server exposes four tools:

| Tool | Input | What it does |
|------|-------|--------------|
| `resolve_injection` | `{ "interface_name": "UserRepository" }` | Returns the concrete bean the Spring container will select, respecting `@Qualifier`, `@Primary`, and type matching |
| `trace_api_flow` | `{ "method": "GET", "path": "/api/v1/users" }` | Follows `ROUTES_TO → CALLS*` edges to return the full call chain from controller to repository |
| `analyze_impact` | `{ "class_name": "UserRepository" }` | Reverse-traverses injection and call edges to find all direct and transitive dependents and affected endpoints |
| `find_beans` | `{ "stereotype": "@Service" }` (optional) | Lists all Spring-managed beans, optionally filtered by stereotype |

All graph-traversal tools return a `{ nodes, edges }` envelope.

## Connecting to Claude

Add Chorreador to your Claude MCP configuration:

```json
{
  "mcpServers": {
    "chorreador": {
      "command": "node",
      "args": ["/path/to/chorreador/mcp/dist/index.js"],
      "env": {
        "KUZU_DB_PATH": "/path/to/your/project/chorreador.kuzu"
      }
    }
  }
}
```

## Status

| Milestone | Status |
|-----------|--------|
| M1 — Proof of Concept: annotation parsing, graph schema, basic MCP tools | ✅ Complete |
| M2 — MCP Alpha: full `resolve_injection` + `trace_api_flow` with Claude integration | In progress |
| M3 — Incremental Indexing: cold-start checksum reconciliation + FS watcher patches | Planned |
| M4 — Full Tool Suite: `analyze_impact`, `find_beans`, HTTP API | Planned |
| M5 — Multi-module & Extensibility: pluggable annotation resolvers, Micronaut/Quarkus | Planned |
