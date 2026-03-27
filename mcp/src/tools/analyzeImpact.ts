import { z } from "zod";
import type { KuzuClient } from "../graph/KuzuClient.js";

export const analyzeImpactSchema = z.object({
  class_name: z.string().describe("Simple or fully-qualified class name to analyse"),
});

export async function analyzeImpact(
  args: z.infer<typeof analyzeImpactSchema>,
  graph: KuzuClient
) {
  const directRows = await graph.query(`
    MATCH (b:SpringBean)-[:INJECTS_INTO]->(c:Class)
    WHERE c.simpleName = '${args.class_name}' OR c.fqn = '${args.class_name}'
    RETURN b.fqn AS dependent
  `);

  const directDependents = directRows.map((r) => r.dependent as string);

  const transitiveRows = await graph.query(`
    MATCH (b:SpringBean)-[:INJECTS_INTO*2..5]->(c:Class)
    WHERE c.simpleName = '${args.class_name}' OR c.fqn = '${args.class_name}'
    RETURN DISTINCT b.fqn AS dependent
  `);

  const transitiveDependents = transitiveRows
    .map((r) => r.dependent as string)
    .filter((d) => !directDependents.includes(d));

  const endpointRows = await graph.query(`
    MATCH (e:ApiEndpoint)-[:ROUTES_TO]->(m:Method)-[:DEFINED_IN]->(c:Class)
    WHERE c.simpleName = '${args.class_name}' OR c.fqn = '${args.class_name}'
    RETURN e.httpMethod AS method, e.path AS path
  `);

  const affectedEndpoints = endpointRows.map((r) => `${r.method} ${r.path}`);

  return { direct_dependents: directDependents, transitive_dependents: transitiveDependents, affected_endpoints: affectedEndpoints };
}
