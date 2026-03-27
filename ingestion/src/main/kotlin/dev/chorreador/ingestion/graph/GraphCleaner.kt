package dev.chorreador.ingestion.graph

import org.slf4j.LoggerFactory
import java.io.File

private val log = LoggerFactory.getLogger("GraphCleaner")

/**
 * Removes all graph nodes and edges that originate from a given source file.
 *
 * Deletion order matters — edges must be gone (or DETACH DELETE used) before
 * their owning node is removed. KuzuDB 0.10 supports DETACH DELETE, which drops
 * the node and all incident edges in a single statement.
 *
 * ApiEndpoints have no filePath property, so they are located via the ROUTES_TO
 * edge to a Method that does carry filePath.
 *
 * SpringBeans share fqn with their backing Class, so they are found by joining
 * against the Class nodes first.
 */
fun cleanupFile(filePath: String, graph: GraphClient) {
    val esc = filePath.replace("'", "\\'")
    log.info("Removing graph nodes for: {}", filePath)

    // 1. SpringBeans whose backing class lives in this file
    val classFqns = graph.query("MATCH (c:Class {filePath: '$esc'}) RETURN c.fqn AS fqn")
        .mapNotNull { it["fqn"] as? String }

    for (fqn in classFqns) {
        val escapedFqn = fqn.replace("'", "\\'")
        graph.execute("MATCH (b:SpringBean {fqn: '$escapedFqn'}) DETACH DELETE b")
    }

    // 2. ApiEndpoints that route to a method defined in this file
    graph.execute("""
        MATCH (e:ApiEndpoint)-[:ROUTES_TO]->(m:Method {filePath: '$esc'})
        DETACH DELETE e
    """.trimIndent())

    // 3. Methods defined in this file
    graph.execute("MATCH (m:Method {filePath: '$esc'}) DETACH DELETE m")

    // 4. Classes and interfaces defined in this file
    graph.execute("MATCH (c:Class {filePath: '$esc'}) DETACH DELETE c")
    graph.execute("MATCH (i:Interface {filePath: '$esc'}) DETACH DELETE i")

    log.debug("Cleanup complete for: {}", filePath)
}

/**
 * Returns all file paths currently referenced by Class or Interface nodes in the
 * graph whose backing file no longer exists on disk.
 */
fun findOrphanedFilePaths(graph: GraphClient): List<String> {
    val stored = mutableSetOf<String>()

    graph.query("MATCH (c:Class) RETURN DISTINCT c.filePath AS fp")
        .mapNotNull { it["fp"] as? String }
        .forEach { stored.add(it) }

    graph.query("MATCH (i:Interface) RETURN DISTINCT i.filePath AS fp")
        .mapNotNull { it["fp"] as? String }
        .forEach { stored.add(it) }

    return stored.filter { !File(it).exists() }
}
