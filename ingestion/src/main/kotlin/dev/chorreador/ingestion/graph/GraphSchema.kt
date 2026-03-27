package dev.chorreador.ingestion.graph

import org.slf4j.LoggerFactory

/**
 * Declares the KuzuDB schema (node tables + rel tables).
 * KuzuDB enforces a strict schema — every property listed here is mandatory
 * on every node/edge of that type.
 *
 * Safe to call on an already-initialised database: IF NOT EXISTS guards each statement.
 */
object GraphSchema {

    private val log = LoggerFactory.getLogger(GraphSchema::class.java)

    private val NODE_TABLES = listOf(
        """
        CREATE NODE TABLE IF NOT EXISTS Class (
            fqn         STRING,
            simpleName  STRING,
            filePath    STRING,
            lineStart   INT64,
            checksum    STRING,
            PRIMARY KEY (fqn)
        )
        """,
        """
        CREATE NODE TABLE IF NOT EXISTS Interface (
            fqn         STRING,
            simpleName  STRING,
            filePath    STRING,
            checksum    STRING,
            PRIMARY KEY (fqn)
        )
        """,
        """
        CREATE NODE TABLE IF NOT EXISTS Method (
            signature   STRING,
            name        STRING,
            returnType  STRING,
            filePath    STRING,
            lineStart   INT64,
            PRIMARY KEY (signature)
        )
        """,
        """
        CREATE NODE TABLE IF NOT EXISTS SpringBean (
            fqn         STRING,
            stereotype  STRING,
            qualifier   STRING,
            isPrimary   BOOLEAN,
            source      STRING,
            PRIMARY KEY (fqn)
        )
        """,
        """
        CREATE NODE TABLE IF NOT EXISTS ApiEndpoint (
            id          STRING,
            path        STRING,
            httpMethod  STRING,
            produces    STRING,
            consumes    STRING,
            PRIMARY KEY (id)
        )
        """
    )

    private val REL_TABLES = listOf(
        "CREATE REL TABLE IF NOT EXISTS IMPLEMENTS (FROM Class TO Interface)",
        "CREATE REL TABLE IF NOT EXISTS EXTENDS    (FROM Class TO Class)",
        "CREATE REL TABLE IF NOT EXISTS INJECTS_INTO (FROM SpringBean TO Class, FROM SpringBean TO Interface, fieldName STRING, qualifier STRING, status STRING)",
        "CREATE REL TABLE IF NOT EXISTS CALLS     (FROM Method TO Method, callSite INT64)",
        "CREATE REL TABLE IF NOT EXISTS ROUTES_TO (FROM ApiEndpoint TO Method)",
        "CREATE REL TABLE IF NOT EXISTS DEFINED_IN (FROM Method TO Class)",
        "CREATE REL TABLE IF NOT EXISTS OVERRIDES  (FROM Method TO Method)",
        "CREATE REL TABLE IF NOT EXISTS RETURNS    (FROM Method TO Class)",
        "CREATE REL TABLE IF NOT EXISTS HAS_FIELD  (FROM Class TO Class, fieldName STRING)",
        "CREATE REL TABLE IF NOT EXISTS CREATES_BEAN (FROM Method TO SpringBean)"
    )

    fun initialise(graph: GraphClient) {
        (NODE_TABLES + REL_TABLES).forEach { ddl ->
            val stmt = ddl.trimIndent().replace("\n", " ").replace(Regex("\\s+"), " ").trim()
            log.debug("DDL: {}", stmt)
            graph.execute(stmt)
        }
        log.info("Schema initialised.")
    }
}
