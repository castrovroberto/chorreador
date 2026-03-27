package dev.chorreador.ingestion.watcher

import com.github.javaparser.StaticJavaParser
import dev.chorreador.ingestion.graph.GraphClient
import dev.chorreador.ingestion.parser.SpringAnnotationResolver
import org.slf4j.LoggerFactory
import java.io.File
import java.nio.file.*
import java.security.MessageDigest

/**
 * Watches a project directory for .java file changes and triggers incremental
 * graph patches. Uses Java NIO WatchService (works on macOS, Linux, Windows).
 *
 * M1 scope: re-parses the changed file on MODIFY/CREATE events.
 * Deleted-file cleanup (node removal) is a TODO for M3.
 */
class FileSystemWatcher(private val projectDir: File, private val graph: GraphClient) {

    private val log = LoggerFactory.getLogger(FileSystemWatcher::class.java)
    private val resolver = SpringAnnotationResolver(graph)

    fun watch() {
        val watchService = FileSystems.getDefault().newWatchService()
        registerAll(projectDir.toPath(), watchService)

        while (true) {
            val key = watchService.take()
            for (event in key.pollEvents()) {
                val kind = event.kind()
                if (kind == StandardWatchEventKinds.OVERFLOW) continue

                @Suppress("UNCHECKED_CAST")
                val changed = (key.watchable() as Path).resolve((event as WatchEvent<Path>).context())
                if (changed.toString().endsWith(".java")) {
                    log.info("File changed: {}", changed)
                    reindex(changed.toFile())
                }

                // Register any newly created directories
                if (kind == StandardWatchEventKinds.ENTRY_CREATE && changed.toFile().isDirectory) {
                    registerAll(changed, watchService)
                }
            }
            key.reset()
        }
    }

    private fun reindex(file: File) {
        try {
            val checksum = file.checksum()
            val cu = StaticJavaParser.parse(file)
            resolver.resolve(cu, file.absolutePath, checksum)
            log.info("Re-indexed: {}", file.name)
        } catch (e: Exception) {
            log.warn("Failed to re-index {}: {}", file.name, e.message)
        }
    }

    private fun registerAll(root: Path, watchService: WatchService) {
        Files.walk(root)
            .filter { Files.isDirectory(it) }
            .forEach { dir ->
                dir.register(
                    watchService,
                    StandardWatchEventKinds.ENTRY_CREATE,
                    StandardWatchEventKinds.ENTRY_MODIFY
                )
            }
    }

    private fun File.checksum(): String {
        val digest = MessageDigest.getInstance("SHA-256")
        return digest.digest(readBytes()).joinToString("") { "%02x".format(it) }
    }
}
