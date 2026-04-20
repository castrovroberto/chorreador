import { z } from "zod";
import type { KuzuClient } from "../graph/KuzuClient.js";

export const findBeansSchema = z.object({
  stereotype: z.string().optional().describe("Optional stereotype filter e.g. @Service, @Repository"),
});

export async function findBeans(
  args: z.infer<typeof findBeansSchema>,
  graph: KuzuClient
) {
  const filter = args.stereotype
    ? `WHERE b.stereotype = '${args.stereotype}'`
    : "";

  const beanRows = await graph.query(`
    MATCH (b:SpringBean) ${filter}
    RETURN b.fqn AS fqn, b.stereotype AS stereotype, b.qualifier AS qualifier, b.isPrimary AS is_primary
  `);

  // For each bean, find what injects it
  const result = await Promise.all(
    beanRows.map(async (bean) => {
      const injectedBy = await graph.query(`
        MATCH (b:SpringBean {fqn: '${bean.fqn}'})-[:INJECTS_INTO]->(c)
        WHERE c:Class OR c:Interface
        RETURN c.fqn AS injected_into
      `);
      return { ...bean, injected_by: injectedBy.map((r) => r.injected_into) };
    })
  );

  return result;
}
