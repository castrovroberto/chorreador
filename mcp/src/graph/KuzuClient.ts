import kuzu from "kuzu";

/**
 * Thin wrapper around the KuzuDB Node.js binding.
 * The database is opened read-only from the MCP server's perspective
 * (the ingestion engine is the sole writer).
 */
export class KuzuClient {
  private db: InstanceType<typeof kuzu.Database>;
  private conn: InstanceType<typeof kuzu.Connection>;

  constructor(dbPath: string) {
    this.db = new kuzu.Database(dbPath);
    this.conn = new kuzu.Connection(this.db);
  }

  async query(cypher: string): Promise<Record<string, unknown>[]> {
    const result = await this.conn.query(cypher);
    return result.getAll();
  }

  close(): void {
    this.conn.close();
    this.db.close();
  }
}
