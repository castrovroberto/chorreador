.PHONY: build-ingestion build-mcp index-sample watch-sample mcp-dev

DB_PATH ?= ./chorreador.kuzu

# ── Ingestion Engine ──────────────────────────────────────────────────────────

build-ingestion:
	cd ingestion && ./gradlew jar

# Index the synthetic sample app
index-sample: build-ingestion
	cd ingestion && ./gradlew run --args="../sample-app/src --db ../$(DB_PATH)"

# Index and then watch for changes
watch-sample: build-ingestion
	cd ingestion && ./gradlew run --args="../sample-app/src --db ../$(DB_PATH) --watch"

# ── MCP Server ────────────────────────────────────────────────────────────────

build-mcp:
	cd mcp && npm install && npm run build

mcp-dev:
	cd mcp && KUZU_DB_PATH=../$(DB_PATH) npm run dev

mcp-start: build-mcp
	cd mcp && KUZU_DB_PATH=../$(DB_PATH) npm start
