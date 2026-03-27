package dev.chorreador.ingestion

import dev.chorreador.ingestion.cli.IndexCommand
import picocli.CommandLine
import kotlin.system.exitProcess

fun main(args: Array<String>) {
    val exitCode = CommandLine(IndexCommand()).execute(*args)
    exitProcess(exitCode)
}
