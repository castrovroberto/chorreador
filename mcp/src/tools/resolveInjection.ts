import { z } from "zod";
import type { KuzuClient } from "../graph/KuzuClient.js";

export const resolveInjectionSchema = z.object({
  interface_name: z.string().describe("Simple or fully-qualified name of the interface to resolve"),
});

export async function resolveInjection(
  args: z.infer<typeof resolveInjectionSchema>,
  graph: KuzuClient
) {
  const rows = await graph.query(`
    MATCH (c:Class)-[:IMPLEMENTS]->(i:Interface)
    WHERE i.simpleName = '${args.interface_name}' OR i.fqn = '${args.interface_name}'
    MATCH (b:SpringBean {fqn: c.fqn})
    RETURN b.fqn AS concrete_class, b.stereotype AS stereotype, b.qualifier AS qualifier, b.isPrimary AS is_primary
  `);

  if (rows.length === 0) {
    return { error: `No Spring bean found implementing '${args.interface_name}'` };
  }

  if (rows.length === 1) {
    return rows[0];
  }

  // Multiple candidates — prefer @Primary bean if exactly one is marked
  const primaryCandidates = rows.filter((r) => r.is_primary === true);
  if (primaryCandidates.length === 1) {
    return primaryCandidates[0];
  }
  return { candidates: rows, warning: "Multiple beans implement this interface — check @Primary or @Qualifier" };
}
