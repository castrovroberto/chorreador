import { z } from "zod";
import type { KuzuClient } from "../graph/KuzuClient.js";

export const traceApiFlowSchema = z.object({
  method: z.enum(["GET", "POST", "PUT", "DELETE", "PATCH", "REQUEST"]),
  path: z.string().describe("The API path, e.g. /api/v1/users"),
});

export async function traceApiFlow(
  args: z.infer<typeof traceApiFlowSchema>,
  graph: KuzuClient
) {
  const endpointId = `${args.method}:${args.path}`;

  // Entry point + immediate handler
  const entryRows = await graph.query(`
    MATCH (e:ApiEndpoint {id: '${endpointId}'})-[:ROUTES_TO]->(m:Method)
    RETURN e.id AS ep_id, e.path AS ep_path, e.httpMethod AS http_method,
           m.signature AS method_sig, m.name AS method_name
  `);

  if (entryRows.length === 0) {
    return { error: `No endpoint found for ${args.method} ${args.path}` };
  }

  const handlerSig = entryRows[0].method_sig as string;

  // Follow CALLS edges up to 5 hops (configurable in M4)
  const callRows = await graph.query(`
    MATCH (start:Method {signature: '${handlerSig}'})-[:CALLS*1..5]->(m:Method)
    RETURN m.signature AS signature, m.name AS name, m.filePath AS filePath
  `);

  // Fetch the actual call edges between all reachable methods to preserve graph topology
  const allSigs = [handlerSig, ...callRows.map((r) => r.signature as string)];
  const sigList = allSigs.map((s) => `'${s}'`).join(", ");

  const edgeRows = await graph.query(`
    MATCH (caller:Method)-[e:CALLS]->(callee:Method)
    WHERE caller.signature IN [${sigList}] AND callee.signature IN [${sigList}]
    RETURN caller.signature AS from_sig, callee.signature AS to_sig, e.callSite AS call_site
  `);

  const nodes = [
    { id: "ep_0", type: "ApiEndpoint", path: entryRows[0].ep_path, httpMethod: entryRows[0].http_method },
    { id: handlerSig, type: "Method", signature: handlerSig, name: entryRows[0].method_name },
    ...callRows.map((r) => ({ id: r.signature as string, type: "Method", signature: r.signature, name: r.name })),
  ];

  const edges = [
    { from: "ep_0", to: handlerSig, type: "ROUTES_TO" },
    ...edgeRows.map((e) => ({ from: e.from_sig, to: e.to_sig, type: "CALLS", callSite: e.call_site })),
  ];

  return { nodes, edges };
}
