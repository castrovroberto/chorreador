package dev.chorreador.ingestion.graph

import com.kuzudb.Database
import com.kuzudb.Connection
import org.slf4j.LoggerFactory
import java.io.File

/**
 * Thin wrapper around KuzuDB that manages the database and connection lifecycle.
 * Implements AutoCloseable so it can be used in a `use {}` block.
 */
class GraphClient(dbDir: File) : AutoCloseable {

    private val log = LoggerFactory.getLogger(GraphClient::class.java)

    private val database: Database = Database(dbDir.absolutePath)
    val connection: Connection = Connection(database)

    fun execute(cypher: String) {
        log.debug("Executing: {}", cypher)
        connection.query(cypher).use { result ->
            if (!result.isSuccess) {
                throw RuntimeException("Cypher error: ${result.getErrorMessage()}")
            }
        }
    }

    fun query(cypher: String): List<Map<String, Any?>> {
        val rows = mutableListOf<Map<String, Any?>>()
        connection.query(cypher).use { result ->
            if (!result.isSuccess) throw RuntimeException("Cypher error: ${result.getErrorMessage()}")
            val numCols = result.getNumColumns()
            while (result.hasNext()) {
                val tuple = result.getNext()
                val row = mutableMapOf<String, Any?>()
                for (i in 0 until numCols) {
                    row[result.getColumnName(i)] = tuple.getValue(i).toString()
                }
                rows.add(row)
            }
        }
        return rows
    }

    override fun close() {
        connection.close()
        database.close()
    }
}
