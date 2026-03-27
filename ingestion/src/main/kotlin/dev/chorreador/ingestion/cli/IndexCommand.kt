package dev.chorreador.ingestion.cli

import dev.chorreador.ingestion.graph.GraphClient
import dev.chorreador.ingestion.graph.GraphSchema
import dev.chorreador.ingestion.parser.SourceWalker
import dev.chorreador.ingestion.watcher.FileSystemWatcher
import org.slf4j.LoggerFactory
import picocli.CommandLine.Command
import picocli.CommandLine.Option
import picocli.CommandLine.Parameters
import java.io.File
import java.util.concurrent.Callable

@Command(
    name = "index",
    mixinStandardHelpOptions = true,
    version = ["chorreador-ingestion 0.1.0"],
    description = ["Parse a Spring Boot project and write the bean graph to KuzuDB."]
)
class IndexCommand : Callable<Int> {

    private val log = LoggerFactory.getLogger(IndexCommand::class.java)

    @Parameters(index = "0", description = ["Root directory of the Spring Boot project to index."])
    lateinit var projectDir: File

    @Option(names = ["--db"], description = ["KuzuDB database directory (default: ./chorreador.kuzu)"])
    var dbDir: File = File("chorreador.kuzu")

    @Option(names = ["--watch"], description = ["Keep running and watch for file changes after initial index."])
    var watch: Boolean = false

    override fun call(): Int {
        if (!projectDir.isDirectory) {
            log.error("Project directory does not exist: {}", projectDir.absolutePath)
            return 1
        }

        log.info("Opening graph database at: {}", dbDir.absolutePath)
        GraphClient(dbDir).use { graph ->
            log.info("Initialising schema...")
            GraphSchema.initialise(graph)

            log.info("Indexing project: {}", projectDir.absolutePath)
            val walker = SourceWalker(graph)
            walker.walk(projectDir)
            log.info("Initial index complete.")

            if (watch) {
                log.info("Watching for changes (Ctrl-C to stop)...")
                FileSystemWatcher(projectDir, graph).watch()
            }
        }
        return 0
    }
}
