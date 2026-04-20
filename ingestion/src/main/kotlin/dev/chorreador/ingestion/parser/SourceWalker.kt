package dev.chorreador.ingestion.parser

import com.github.javaparser.ParserConfiguration
import com.github.javaparser.StaticJavaParser
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver
import dev.chorreador.ingestion.graph.GraphClient
import dev.chorreador.ingestion.graph.cleanupFile
import dev.chorreador.ingestion.graph.findOrphanedFilePaths
import org.slf4j.LoggerFactory
import java.io.File
import java.security.MessageDigest

/**
 * Configures JavaParser's static symbol resolver for the given source root.
 *
 * CombinedTypeSolver resolution order:
 *  1. JavaParserTypeSolver — resolves types declared within the project source tree,
 *     enabling cross-class method call resolution and accurate CALLS edges.
 *  2. ReflectionTypeSolver — fallback for JDK and classpath types.
 *
 * Called from both SourceWalker.walk() and FileSystemWatcher.watch() so that
 * every parse — initial index or incremental re-index — uses the same resolver.
 */
internal fun configureStaticParser(sourceRoot: File) {
    val typeSolver = CombinedTypeSolver(
        JavaParserTypeSolver(sourceRoot),
        ReflectionTypeSolver()
    )
    StaticJavaParser.getParserConfiguration()
        .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21)
        .setSymbolResolver(JavaSymbolSolver(typeSolver))
}

/**
 * Walks a project directory, parses every .java file with JavaParser,
 * and delegates annotation resolution to SpringAnnotationResolver.
 *
 * On each call to walk():
 *  1. Files whose SHA-256 checksum matches the stored value are skipped.
 *  2. After indexing, any file path recorded in the graph that no longer
 *     exists on disk is cleaned up (cold-start orphan pruning).
 */
class SourceWalker(private val graph: GraphClient) {

    private val log = LoggerFactory.getLogger(SourceWalker::class.java)
    private val resolver = SpringAnnotationResolver(graph)

    fun walk(projectDir: File) {
        configureStaticParser(projectDir)
        val sourceFiles = projectDir.walkTopDown()
            .filter { it.isFile && it.extension == "java" }
            .toList()

        log.info("Found {} Java source files", sourceFiles.size)

        var indexed = 0
        var skipped = 0

        for (file in sourceFiles) {
            try {
                val checksum = file.checksum()
                if (isUnchanged(file.absolutePath, checksum)) {
                    log.debug("Skipping unchanged: {}", file.name)
                    skipped++
                    continue
                }
                val cu = StaticJavaParser.parse(file)
                resolver.resolve(cu, file.absolutePath, checksum)
                indexed++
            } catch (e: Exception) {
                log.warn("Failed to parse {}: {}", file.name, e.message)
            }
        }

        log.info("Indexed: {}, skipped (unchanged): {}", indexed, skipped)
        pruneOrphans()
    }

    // ── Helpers ───────────────────────────────────────────────────────────────

    /**
     * Returns true when the graph already holds a node for this file whose
     * stored checksum matches. Checks Class nodes first, then Interface nodes
     * (a file containing only interfaces will have no Class node).
     */
    private fun isUnchanged(absolutePath: String, checksum: String): Boolean {
        val esc = absolutePath.replace("'", "\\'")
        val classRow = graph.query(
            "MATCH (c:Class {filePath: '$esc'}) RETURN c.checksum AS checksum LIMIT 1"
        )
        if (classRow.isNotEmpty()) return classRow[0]["checksum"] == checksum

        val ifaceRow = graph.query(
            "MATCH (i:Interface {filePath: '$esc'}) RETURN i.checksum AS checksum LIMIT 1"
        )
        return ifaceRow.isNotEmpty() && ifaceRow[0]["checksum"] == checksum
    }

    /**
     * Finds file paths in the graph that no longer exist on disk and removes
     * their nodes/edges. Handles files deleted between indexing runs.
     */
    private fun pruneOrphans() {
        val orphans = findOrphanedFilePaths(graph)
        if (orphans.isEmpty()) {
            log.debug("No deleted files to prune.")
            return
        }
        log.info("Pruning {} deleted file(s) from graph", orphans.size)
        orphans.forEach { cleanupFile(it, graph) }
    }

    private fun File.checksum(): String {
        val digest = MessageDigest.getInstance("SHA-256")
        return digest.digest(readBytes()).joinToString("") { "%02x".format(it) }
    }
}
