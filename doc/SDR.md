# System Design Requirements
## Chorreador — Spring-Aware AI Context Engine

**Version:** 0.3
**Date:** 2026-03-18
**Status:** Draft

---

## 1. Problem Statement

Static text search (grep, LSP, embeddings) fails on Spring Boot codebases because the framework resolves dependencies, routes, and beans at runtime via classpath scanning, reflection, and the IoC container. An AI agent navigating such a codebase without runtime-aware context will misattribute wiring, miss concrete implementations behind interfaces, and produce unreliable call-chain traces.

**Chorreador** is a local, offline tool that emulates the Spring IoC container's resolution logic at index time, storing the result in a queryable graph so AI agents can reason about the codebase correctly.

---

## 2. Goals

### 2.1 Functional Requirements

| ID | Requirement |
|----|-------------|
| F-01 | Parse Java/Kotlin Spring Boot codebases locally; no source code leaves the machine. Parsing `pom.xml` / `build.gradle` to build a local classpath cache is required for accurate type resolution (see §6). |
| F-02 | Resolve Spring Core annotations (`@Component`, `@Service`, `@Repository`, `@Bean`, `@Autowired`, `@Qualifier`, `@Primary`) to concrete implementation mappings. |
| F-03 | Resolve Spring Web annotations (`@RestController`, `@RequestMapping`, `@GetMapping`, `@PostMapping`, `@PutMapping`, `@DeleteMapping`, `@PatchMapping`) to structured API endpoint nodes. |
| F-04 | Expose an MCP server with well-defined tools consumable by Claude, Cursor, and other MCP-compatible agents. |
| F-05 | Provide the same graph as a queryable HTTP/WebSocket API for dashboard or external tooling consumers. |

### 2.2 Non-Functional Requirements

| ID | Requirement |
|----|-------------|
| NF-01 | **Low latency:** Graph queries must resolve in < 100 ms to stay within typical agent tool-call budgets. |
| NF-02 | **Incremental updates:** File-change events must trigger targeted node/edge patches, not full re-indexing. On cold start, the engine performs a fast directory walk comparing current file checksums against stored checksums in KuzuDB, applies incremental patches for any drift, and only then starts the FS Watcher. |
| NF-03 | **Offline-first:** All processing and storage runs on the developer's machine with no external service dependencies. |
| NF-04 | **Extensibility:** The annotation resolver must be pluggable — adding support for new frameworks (Micronaut, Quarkus) should not require changes to the graph layer or MCP server. |

---

## 3. High-Level Architecture

Three decoupled local processes communicate via a shared embedded graph database.

```
┌─────────────────────────────────────────────────────────┐
│                      Developer Machine                   │
│                                                         │
│  ┌─────────────────┐      ┌──────────────────────────┐  │
│  │ Ingestion Engine│─────▶│  Graph Database (Embedded)│  │
│  │  (Java/Kotlin)  │      │  KuzuDB / Neo4j Embedded  │  │
│  │                 │◀─────│                           │  │
│  │  FS Watcher     │      └──────────┬───────────────┘  │
│  └─────────────────┘                 │                   │
│                                      │                   │
│                          ┌───────────▼──────────────┐    │
│                          │      MCP Server           │    │
│                          │   (Node.js / Python)      │    │
│                          │                           │    │
│                          └──────┬──────────┬────────┘    │
│                                 │          │              │
│                          MCP protocol   HTTP/WS API      │
│                                 │          │              │
│                     ┌───────────▼─┐  ┌────▼───────────┐  │
│                     │ Claude/Cursor│  │   Dashboard UI  │  │
│                     └─────────────┘  └────────────────┘  │
└─────────────────────────────────────────────────────────┘
```

### Components

| Component | Responsibility | Technology |
|-----------|---------------|------------|
| **Ingestion Engine** | Walk the AST, resolve Spring annotations, write graph nodes/edges, watch for file changes. | Java or Kotlin + JavaParser or Spoon |
| **Graph Database** | Persist and query code metadata with millisecond-latency graph traversals. | KuzuDB (preferred for embedded, Cypher-compatible, no JVM dependency) |
| **MCP Server** | Translate MCP tool invocations into graph queries; stream results back to agents. | Node.js (TypeScript) or Python |
| **Dashboard (optional)** | Visualize the graph, track refactoring progress, monitor codebase complexity over time. | Any consumer of the HTTP/WS API |

---

## 4. Graph Schema (Data Model)

### 4.1 Nodes

| Node Label | Key Properties | Notes |
|------------|---------------|-------|
| `Class` | `fqn`, `simpleName`, `filePath`, `lineStart`, `checksum` | Any Java/Kotlin class. `checksum` is used for cold-start drift detection. |
| `Interface` | `fqn`, `simpleName`, `filePath`, `checksum` | |
| `Method` | `signature`, `name`, `returnType`, `filePath`, `lineStart` | Owned by a Class or Interface |
| `SpringBean` | `fqn`, `stereotype` (`@Service`/`@Component`/etc.), `qualifier`, `primary`, `source` (`STEREOTYPE` \| `BEAN_METHOD`) | Can be instantiated via a class stereotype (`@Component`, `@Service`, etc.) or via a `@Bean` factory method inside a `@Configuration` class. In the latter case, the bean's type may be a third-party class with no corresponding `Class` node in the source graph. |
| `ApiEndpoint` | `path`, `httpMethod`, `produces`, `consumes` | Derived from mapping annotations |

### 4.2 Edges

| Edge | From → To | Properties | Semantics |
|------|-----------|-----------|-----------|
| `IMPLEMENTS` | Class → Interface | — | Class implements interface |
| `EXTENDS` | Class → Class | — | Inheritance |
| `INJECTS_INTO` | SpringBean → Class | `fieldName`, `qualifier` | `@Autowired` / constructor injection resolution |
| `CALLS` | Method → Method | `callSite` (line number) | Direct method invocation |
| `ROUTES_TO` | ApiEndpoint → Method | — | Entry point → handler |
| `DEFINED_IN` | Method → Class | — | Ownership |
| `OVERRIDES` | Method → Method | — | Polymorphic override |
| `RETURNS` | Method → Class | — | Return type of the method; enables agents to follow the data contract flowing out of an API or service call |
| `HAS_FIELD` | Class → Class | `fieldName` | Composition for non-bean types (POJOs, DTOs, value objects) that are not Spring-managed |
| `CREATES_BEAN` | Method → SpringBean | — | A `@Bean` factory method inside a `@Configuration` class produces a `SpringBean`; used when the bean's type has no source `Class` node |

---

## 5. MCP Tool Definitions

The MCP server registers the following tools. All inputs and outputs are JSON. Graph-traversal tools return a structured `{ nodes, edges }` envelope so agents can reason about directionality explicitly rather than inferring it from an ordered array.

### `resolve_injection`
```
Input:  { "interface_name": "UserRepository" }
Output: { "concrete_class": "JpaUserRepository", "stereotype": "@Repository", "qualifier": null }
```
Traverses `IMPLEMENTS` and `INJECTS_INTO` edges to find the Spring-managed bean the container will select at runtime.

---

### `trace_api_flow`
```
Input:  { "method": "GET", "path": "/api/v1/users" }
Output: {
  "nodes": [
    { "id": "ep_1",  "type": "ApiEndpoint", "path": "/api/v1/users", "httpMethod": "GET" },
    { "id": "m_1",   "type": "Method", "class": "UserController",    "name": "listUsers" },
    { "id": "m_2",   "type": "Method", "class": "UserService",       "name": "findAll" },
    { "id": "m_3",   "type": "Method", "class": "JpaUserRepository", "name": "findAll" }
  ],
  "edges": [
    { "from": "ep_1", "to": "m_1", "type": "ROUTES_TO" },
    { "from": "m_1",  "to": "m_2", "type": "CALLS", "callSite": 42 },
    { "from": "m_2",  "to": "m_3", "type": "CALLS", "callSite": 17 }
  ]
}
```
Follows `ROUTES_TO → CALLS*` edges depth-first to produce the full call chain from controller to repository.

---

### `analyze_impact`
```
Input:  { "class_name": "UserRepository" }
Output: {
  "direct_dependents": ["UserService"],
  "transitive_dependents": ["UserController", "AdminController"],
  "affected_endpoints": ["GET /api/v1/users", "POST /api/v1/users"]
}
```
Reverse-traverses `INJECTS_INTO` and `CALLS` edges to surface every component that transitively depends on the target class.

---

### `find_beans`
```
Input:  { "stereotype": "@Service" }  // optional filter
Output: [{ "fqn": "...", "stereotype": "...", "injected_by": [...] }]
```
Lists all Spring-managed beans, optionally filtered by stereotype.

---

## 6. Ingestion Pipeline

```
Build Descriptor (pom.xml / build.gradle)
        │
        ▼
  Classpath Cache Builder
        │  (resolves dependency coordinates → local JAR paths;
        │   does not index JAR internals, only makes them available
        │   to the parser for type resolution)
        │
        ▼
Source Files (.java / .kt)
        │
        ▼
  AST Parser (JavaParser / Spoon) [with classpath context]
        │
        ├─ Class/Interface extraction
        ├─ Annotation detection (@Service, @Autowired, @GetMapping, ...)
        ├─ Method signature & return-type extraction
        └─ Call-site detection (MethodCallExpr)
        │
        ▼
  Spring Resolution Layer
        │
        ├─ Interface → Implementation mapping (via @Qualifier / @Primary / type match)
        │    Mimic Spring's bean selection rules in this order:
        │    1. Exact `@Qualifier` match at the injection point
        │    2. Single `@Primary` bean among candidates
        │    3. Unique type match
        │    If none of the above resolve to a single candidate, write the
        │    `INJECTS_INTO` edge with status `UNRESOLVED` rather than picking
        │    arbitrarily or omitting the edge. This mirrors the
        │    `NoUniqueBeanDefinitionException` Spring would throw at runtime.
        ├─ `@Bean` method detection inside `@Configuration` classes →
        │    emit `CREATES_BEAN (Method → SpringBean)` edges
        ├─ Endpoint path normalization (class-level + method-level @RequestMapping)
        └─ Constructor / field / setter injection disambiguation
        │
        ▼
  Graph Writer (Upsert nodes/edges into KuzuDB; store file checksums on Class/Interface nodes)
        │
        ▼
  Cold-Start Reconciliation (on daemon startup)
        │  (directory walk → compare file checksums vs KuzuDB → incremental patch for drift)
        │
        ▼
  File System Watcher (inotify / FSEvents / WatchService)
        │  (on change: re-parse affected file, diff, patch graph)
        ▼
  Incremental Patch
```

---

## 7. Open Decisions

| # | Decision | Options | Recommendation |
|---|----------|---------|----------------|
| D-01 | Graph DB | KuzuDB vs Neo4j embedded vs SQLite | **KuzuDB** — embedded, no JVM, Cypher-compatible, fast columnar storage. Note: KuzuDB enforces a strict schema; node/edge tables and their properties must be declared upfront via DDL. Section 4 effectively defines that DDL — every property listed is mandatory on every node of that type. |
| D-02 | AST Parser | JavaParser vs Spoon | **JavaParser** — lighter weight, sufficient for annotation-only traversal |
| D-03 | MCP Server language | Node.js vs Python | **TypeScript/Node.js** — better MCP SDK maturity, async I/O for query fan-out |
| D-04 | Call-graph depth | Full transitive vs configurable depth cap | Start with configurable cap (default: 5 hops) to bound query latency |
| D-05 | Multi-module Maven/Gradle support | Single module first vs multi-module from day one | **Single module first**, expand to multi-module in v0.2 |
| D-06 | Single-runtime vs multi-runtime | Separate Java (Ingestion) + Node.js (MCP) processes vs single JVM process using a Java MCP SDK | **Defer to M2.** Java MCP SDKs are emerging but less mature. Re-evaluate at M2 when MCP tooling landscape is clearer; a single `.jar` daemon would eliminate IPC overhead and simplify deployment. |

---

## 8. Milestones

| Milestone | Scope |
|-----------|-------|
| **M1 — Proof of Concept** | Classpath cache built from `pom.xml`; JavaParser reads a **synthetic** Spring Boot project (one `@RestController`, one `@Service` interface with two implementations — one marked `@Primary` — and one `@Repository`) with classpath context; `@Service`/`@Autowired` nodes and `INJECTS_INTO` edges land in KuzuDB with file checksums; `@Primary` resolution produces a single non-ambiguous `INJECTS_INTO` edge. Manual Cypher queries return correct beans. Do not target a production codebase until this synthetic baseline passes. |
| **M2 — MCP Alpha** | MCP server exposes `resolve_injection` and `trace_api_flow` with `{ nodes, edges }` output envelope. Claude can navigate a sample codebase via tool calls. Revisit D-06 (single JVM runtime). |
| **M3 — Incremental Indexing** | Cold-start reconciliation via checksum diff. File watcher triggers targeted graph patches on save. Full re-index is no longer required. |
| **M4 — Full Tool Suite** | `analyze_impact` and `find_beans` complete. HTTP API available for dashboard consumption. |
| **M5 — Multi-module & Extensibility** | Multi-module Maven/Gradle support. Pluggable annotation resolver interface for non-Spring frameworks. |
