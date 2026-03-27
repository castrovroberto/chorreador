declare module "kuzu" {
  export class Database {
    constructor(path: string, bufferManagerSize?: number, enableCompression?: boolean, readOnly?: boolean);
    close(): void;
  }
  export class Connection {
    constructor(db: Database);
    query(cypher: string): Promise<QueryResult>;
    close(): void;
  }
  export class QueryResult {
    getAll(): Promise<Record<string, unknown>[]>;
    close(): void;
  }
  const kuzu: { Database: typeof Database; Connection: typeof Connection; QueryResult: typeof QueryResult };
  export default kuzu;
}
