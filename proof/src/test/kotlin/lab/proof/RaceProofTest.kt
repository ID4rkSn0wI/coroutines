package lab.proof

import lab.fixed.Indexer as FixedIndexer
import lab.given.Indexer as GivenIndexer
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckAssertionError
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import java.io.File
import kotlin.concurrent.thread

@Tag("race-proof")
class RaceProofTest {
    private var firstTraceSaved = false

    @Test
    fun checkTarget() {
        val target = requireNotNull(System.getProperty("kfd.target"))
        require(target in setOf("given", "fixed")) { "Unknown target: $target" }
        firstTraceSaved = false
        val traceFile = File("build/reports/race-proof/$target-first-trace.txt")
        if (traceFile.exists()) check(traceFile.delete()) { "Cannot remove stale trace: $traceFile" }

        val failures = (1..100).count { run ->
            val reproduced = defectReproduced(target)
            println("Run $run/100: reproduced=$reproduced")
            reproduced
        }
        println("RACE-PROOF: $failures/100 runs failed on $target/")
        assertEquals(0, failures, "Counterexample found")
    }

    private fun defectReproduced(target: String): Boolean {
        try {
            Lincheck.runConcurrentTest(invocations = 100) {
                // Each explored schedule starts with a fresh shared indexer.
                when (target) {
                    "given" -> {
                        val indexer = GivenIndexer()
                        recordConcurrently(indexer::record)
                        val result = indexer.snapshot()
                        verifyStats(result.totalLines, result.filesByExtension)
                    }
                    "fixed" -> {
                        val indexer = FixedIndexer()
                        recordConcurrently(indexer::record)
                        val result = indexer.snapshot()
                        verifyStats(result.totalLines, result.filesByExtension)
                    }
                    else -> error("Unknown target: $target")
                }
            }
            return false
        } catch (failure: LincheckAssertionError) {
            val report = failure.message.orEmpty()
            // Lincheck 3.7 reports the original exception and the failing interleaving.
            // Do not count a timeout, agent failure, or unrelated exception as a race.
            val statsFailure = report.lineSequence().any {
                it.trim().startsWith("java.lang.AssertionError: $MISMATCH")
            }
            if (!statsFailure ||
                "= Concurrent test failed =" !in report ||
                "The following interleaving leads to the error:" !in report
            ) throw failure

            if (!firstTraceSaved) {
                val traceFile = File("build/reports/race-proof/$target-first-trace.txt")
                traceFile.parentFile.mkdirs()
                traceFile.writeText(report)
                println("FIRST COUNTEREXAMPLE ($target):\n$report")
                println("Trace saved to ${traceFile.absolutePath}")
                firstTraceSaved = true
            }
            return true
        }
    }

    private fun recordConcurrently(record: (String, Int) -> Unit) {
        // Keep worker exceptions separate from the expected statistics assertion.
        var firstError: Throwable? = null
        var secondError: Throwable? = null
        val first = thread {
            try {
                record("A.kt", 3)
            } catch (failure: Throwable) {
                firstError = failure
            }
        }
        val second = thread {
            try {
                record("B.kt", 5)
            } catch (failure: Throwable) {
                secondError = failure
            }
        }
        first.join()
        second.join()
        firstError?.let { throw it }
        secondError?.let { throw it }
    }

    private fun verifyStats(totalLines: Long, filesByExtension: Map<String, Int>) {
        val expectedFiles = mapOf("kt" to 2)
        if (totalLines != 8L || filesByExtension != expectedFiles) {
            throw AssertionError(
                "$MISMATCH expected totalLines=8, filesByExtension=$expectedFiles; " +
                    "actual totalLines=$totalLines, filesByExtension=$filesByExtension"
            )
        }
    }

    private companion object {
        const val MISMATCH = "INDEXER_STATS_MISMATCH"
    }
}
