package lab.proof

import lab.fixed.Indexer as FixedIndexer
import lab.given.Indexer as GivenIndexer
import org.jetbrains.lincheck.Lincheck
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import kotlin.concurrent.thread

@Tag("race-proof")
class RaceProofTest {
    @Test
    fun checkTarget() {
        val target = requireNotNull(System.getProperty("kfd.target"))
        require(target in setOf("given", "fixed")) { "Unknown target: $target" }
        var firstTracePrinted = false
        val failures = (1..100).count {
            val (reproduced, trace) = defectReproduced(target)
            if (reproduced && !firstTracePrinted && trace != null) {
                firstTracePrinted = true
                println("=== FIRST COUNTEREXAMPLE TRACE ($target) ===")
                println(trace)
                println("=== END TRACE ===")
            }
            reproduced
        }
        println("RACE-PROOF: $failures/100 runs failed on $target/")
        assertEquals(0, failures, "Counterexample found")
    }

    private fun defectReproduced(target: String): Pair<Boolean, String?> {
        try {
            Lincheck.runConcurrentTest {
                if (target == "given") {
                    val indexer = GivenIndexer()
                    val t1 = thread { indexer.record("A.kt", 3) }
                    val t2 = thread { indexer.record("B.kt", 5) }
                    t1.join()
                    t2.join()
                    val stats = indexer.snapshot()
                    if (stats.totalLines != 8L || stats.filesByExtension != mapOf("kt" to 2)) {
                        error(
                            "STATS_MISMATCH: expected totalLines=8, filesByExtension={kt=2}, " +
                                "actual totalLines=${stats.totalLines}, filesByExtension=${stats.filesByExtension}"
                        )
                    }
                } else {
                    val indexer = FixedIndexer()
                    val t1 = thread { indexer.record("A.kt", 3) }
                    val t2 = thread { indexer.record("B.kt", 5) }
                    t1.join()
                    t2.join()
                    val stats = indexer.snapshot()
                    if (stats.totalLines != 8L || stats.filesByExtension != mapOf("kt" to 2)) {
                        error(
                            "STATS_MISMATCH: expected totalLines=8, filesByExtension={kt=2}, " +
                                "actual totalLines=${stats.totalLines}, filesByExtension=${stats.filesByExtension}"
                        )
                    }
                }
            }
            return false to null
        } catch (e: AssertionError) {
            val fullText = buildString {
                appendLine(e.message ?: "")
                e.cause?.let { appendLine(it.stackTraceToString()) }
                appendLine(e.stackTraceToString())
            }
            if ("STATS_MISMATCH" in fullText) {
                return true to (e.message ?: fullText)
            }
            throw e
        } catch (e: Throwable) {
            val fullText = e.stackTraceToString()
            if ("STATS_MISMATCH" in fullText) {
                return true to (e.message ?: fullText)
            }
            throw e
        }
    }
}
