import { McpServer } from "@modelcontextprotocol/sdk/server/mcp.js";
import { StdioServerTransport } from "@modelcontextprotocol/sdk/server/stdio.js";
import { KuzuClient } from "./graph/KuzuClient.js";
import { resolveInjectionSchema, resolveInjection } from "./tools/resolveInjection.js";
import { traceApiFlowSchema, traceApiFlow } from "./tools/traceApiFlow.js";
import { analyzeImpactSchema, analyzeImpact } from "./tools/analyzeImpact.js";
import { findBeansSchema, findBeans } from "./tools/findBeans.js";

const DB_PATH = process.env.KUZU_DB_PATH ?? "./chorreador.kuzu";

const graph = new KuzuClient(DB_PATH);

const server = new McpServer({
  name: "chorreador",
  version: "0.1.0",
});

server.registerTool(
  "resolve_injection",
  {
    description: "Resolve which Spring bean will be injected for a given interface name",
    inputSchema: resolveInjectionSchema,
  },
  async (args) => ({
    content: [{ type: "text", text: JSON.stringify(await resolveInjection(args, graph), null, 2) }],
  })
);

server.registerTool(
  "trace_api_flow",
  {
    description: "Trace the full call chain from an HTTP endpoint down to the repository layer",
    inputSchema: traceApiFlowSchema,
  },
  async (args) => ({
    content: [{ type: "text", text: JSON.stringify(await traceApiFlow(args, graph), null, 2) }],
  })
);

server.registerTool(
  "analyze_impact",
  {
    description: "Find all components that directly or transitively depend on a given class",
    inputSchema: analyzeImpactSchema,
  },
  async (args) => ({
    content: [{ type: "text", text: JSON.stringify(await analyzeImpact(args, graph), null, 2) }],
  })
);

server.registerTool(
  "find_beans",
  {
    description: "List all Spring-managed beans, optionally filtered by stereotype",
    inputSchema: findBeansSchema,
  },
  async (args) => ({
    content: [{ type: "text", text: JSON.stringify(await findBeans(args, graph), null, 2) }],
  })
);

const transport = new StdioServerTransport();
await server.connect(transport);

process.on("SIGINT", () => {
  graph.close();
  process.exit(0);
});
