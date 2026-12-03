package lab.proof

import lab.fixed.Indexer as FixedIndexer
import lab.given.Indexer as GivenIndexer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import kotlin.concurrent.thread

class FixedIndexerTest {
    @Test
    fun matchesSequentialReferenceAcrossMultipleExtensions() {
        val entries = listOf(
            "src/Main.kt" to 12,
            "README.md" to 30,
            "src/Parser.kt" to 7,
            "logo.svg" to 40,
            "src/Report.kt" to 5,
            "build.gradle.kts" to 18,
            "src/App.java" to 25,
            "notes.txt" to 4
        )

        val reference = GivenIndexer()
        for ((path, lines) in entries) {
            reference.record(path, lines)
        }
        val expected = reference.snapshot()

        val fixed = FixedIndexer()
        val chunks = entries.chunked(2)
        val workers = chunks.map { chunk ->
            thread {
                for ((path, lines) in chunk) {
                    fixed.record(path, lines)
                }
            }
        }
        workers.forEach { it.join() }

        val actual = fixed.snapshot()
        assertEquals(expected.totalLines, actual.totalLines)
        assertEquals(expected.filesByExtension, actual.filesByExtension)
    }
}
