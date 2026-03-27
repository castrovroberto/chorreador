package dev.chorreador.ingestion.parser

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver
import dev.chorreador.ingestion.graph.GraphClient
import org.slf4j.LoggerFactory
import java.io.File
import java.security.MessageDigest

/**
 * Walks a project directory, parses every .java file with JavaParser,
 * and delegates annotation resolution to SpringAnnotationResolver.
 */
class SourceWalker(private val graph: GraphClient) {

    private val log = LoggerFactory.getLogger(SourceWalker::class.java)
    private val resolver = SpringAnnotationResolver(graph)

    init {
        val typeSolver = CombinedTypeSolver(ReflectionTypeSolver())
        StaticJavaParser.getParserConfiguration()
            .setSymbolResolver(JavaSymbolSolver(typeSolver))
    }

    fun walk(projectDir: File) {
        val sourceFiles = projectDir.walkTopDown()
            .filter { it.isFile && it.extension == "java" }
            .toList()

        log.info("Found {} Java source files", sourceFiles.size)

        for (file in sourceFiles) {
            try {
                val checksum = file.checksum()
                val cu = StaticJavaParser.parse(file)
                resolver.resolve(cu, file.absolutePath, checksum)
            } catch (e: Exception) {
                log.warn("Failed to parse {}: {}", file.name, e.message)
            }
        }
    }

    private fun File.checksum(): String {
        val digest = MessageDigest.getInstance("SHA-256")
        return digest.digest(readBytes()).joinToString("") { "%02x".format(it) }
    }
}
