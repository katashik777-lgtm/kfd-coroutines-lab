package lab.proof

import lab.fixed.Indexer as FixedIndexer
import lab.given.Indexer as GivenIndexer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import kotlin.concurrent.thread
import kotlin.system.measureNanoTime

class ThroughputTest {
    @Test
    fun measureThroughputAndScaling() {
        val chunks = makeInput()
        val allEntries = chunks.flatten()

        // Sequential reference
        val reference = GivenIndexer()
        for ((path, lines) in allEntries) {
            reference.record(path, lines)
        }
        val expected = reference.snapshot()

        // Verify correctness of fixed/ on 8 threads before benchmarking
        val correctnessCheck = FixedIndexer()
        runParallel(chunks) { path, lines -> correctnessCheck.record(path, lines) }
        val actual = correctnessCheck.snapshot()
        assertEquals(expected.totalLines, actual.totalLines)
        assertEquals(expected.filesByExtension, actual.filesByExtension)

        val warmupRuns = 3
        val measuredRuns = 5

        // Warmup alternating 8-thread runs
        repeat(warmupRuns) {
            val g = GivenIndexer()
            runParallel(chunks) { path, lines -> g.record(path, lines) }
            val f = FixedIndexer()
            runParallel(chunks) { path, lines -> f.record(path, lines) }
            val f1 = FixedIndexer()
            for ((path, lines) in allEntries) {
                f1.record(path, lines)
            }
        }

        val given8Times = mutableListOf<Double>()
        val fixed8Times = mutableListOf<Double>()
        val fixed1Times = mutableListOf<Double>()

        repeat(measuredRuns) {
            val g = GivenIndexer()
            val tGiven = measureNanoTime {
                runParallel(chunks) { path, lines -> g.record(path, lines) }
            } / 1_000_000.0
            given8Times += tGiven

            val f8 = FixedIndexer()
            val tFixed8 = measureNanoTime {
                runParallel(chunks) { path, lines -> f8.record(path, lines) }
            } / 1_000_000.0
            fixed8Times += tFixed8
            assertEquals(expected.totalLines, f8.snapshot().totalLines)

            val f1 = FixedIndexer()
            val tFixed1 = measureNanoTime {
                for ((path, lines) in allEntries) {
                    f1.record(path, lines)
                }
            } / 1_000_000.0
            fixed1Times += tFixed1
            assertEquals(expected.totalLines, f1.snapshot().totalLines)
        }

        val medGiven8 = median(given8Times)
        val medFixed8 = median(fixed8Times)
        val medFixed1 = median(fixed1Times)
        val diffPct = (medFixed8 - medGiven8) / medGiven8 * 100.0
        val scaling = medFixed1 / medFixed8

        println("=== BENCHMARK RESULTS ===")
        println("OS: ${System.getProperty("os.name")} ${System.getProperty("os.version")} (${System.getProperty("os.arch")})")
        println("JDK: ${System.getProperty("java.version")} (${System.getProperty("java.vendor")})")
        println("Available processors: ${Runtime.getRuntime().availableProcessors()}")
        println("Input: $FILES elements, SEED=$SEED, warmup=$warmupRuns, runs=$measuredRuns")
        println("given/, 8 threads (ms): ${given8Times.joinToString(" ") { "%.2f".format(it) }}; median = %.2f".format(medGiven8))
        println("fixed/, 8 threads (ms): ${fixed8Times.joinToString(" ") { "%.2f".format(it) }}; median = %.2f".format(medFixed8))
        println("Time change: %.1f%%".format(diffPct))
        println("fixed/, 1 thread  (ms): ${fixed1Times.joinToString(" ") { "%.2f".format(it) }}; median = %.2f".format(medFixed1))
        println("Scaling fixed/ (t_1 / t_8): %.2fx".format(scaling))
    }

    private fun runParallel(chunks: List<List<Pair<String, Int>>>, record: (String, Int) -> Unit) {
        val workers = chunks.map { chunk ->
            thread {
                for ((path, lines) in chunk) {
                    record(path, lines)
                }
            }
        }
        workers.forEach { it.join() }
    }

    private fun median(values: List<Double>): Double {
        val sorted = values.sorted()
        return sorted[sorted.size / 2]
    }
}
