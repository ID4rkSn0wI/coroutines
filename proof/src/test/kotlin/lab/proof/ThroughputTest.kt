package lab.proof

import lab.fixed.Indexer as FixedIndexer
import lab.given.Indexer as GivenIndexer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import java.io.File
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

@Tag("throughput")
class ThroughputTest {
    private data class Result(val lines: Long, val extensions: Map<String, Int>)
    private data class Sample(val nanos: Long, val result: Result)
    private enum class Variant(val label: String) {
        GIVEN_8("given/, 8 threads"),
        FIXED_8("fixed/, 8 threads"),
        FIXED_1("fixed/, 1 thread")
    }

    @Test
    fun compareThroughput() {
        // Construct the input and the independent sequential reference only once.
        val chunks = makeInput()
        val all = chunks.flatten()
        val expected = Result(
            all.sumOf { it.second.toLong() },
            all.groupingBy { it.first.substringAfterLast('.') }.eachCount()
        )
        val single = listOf(all)
        val variants = Variant.entries
        val samples = variants.associateWith { mutableListOf<Long>() }
        var givenMismatches = 0

        fun run(variant: Variant): Sample = when (variant) {
            Variant.GIVEN_8 -> {
                val indexer = GivenIndexer()
                measure(chunks, indexer::record) {
                    val stats = indexer.snapshot()
                    Result(stats.totalLines, stats.filesByExtension)
                }
            }
            Variant.FIXED_8, Variant.FIXED_1 -> {
                val indexer = FixedIndexer()
                measure(if (variant == Variant.FIXED_8) chunks else single, indexer::record) {
                    val stats = indexer.snapshot()
                    Result(stats.totalLines, stats.filesByExtension)
                }
            }
        }

        fun verify(variant: Variant, sample: Sample) {
            if (variant != Variant.GIVEN_8) {
                assertEquals(expected.lines, sample.result.lines, variant.label)
                assertEquals(expected.extensions, sample.result.extensions, variant.label)
            }
        }

        println("JDK: ${System.getProperty("java.runtime.version")}")
        println("OS: ${System.getProperty("os.name")} ${System.getProperty("os.version")} (${System.getProperty("os.arch")})")
        println("CPU: ${cpuModel()}; available processors: ${Runtime.getRuntime().availableProcessors()}")
        println("Input: $FILES elements, seed=$SEED, $THREADS chunks; warmup=$WARMUP, samples=$SAMPLES")
        verify(Variant.FIXED_8, run(Variant.FIXED_8))
        verify(Variant.FIXED_1, run(Variant.FIXED_1))

        // Rotate the order between rounds to reduce systematic order effects.
        try {
            repeat(WARMUP + SAMPLES) { round ->
                for (offset in variants.indices) {
                    val variant = variants[(round + offset) % variants.size]
                    val sample = run(variant)
                    verify(variant, sample)
                    if (round >= WARMUP) {
                        samples.getValue(variant).add(sample.nanos)
                        if (variant == Variant.GIVEN_8 && sample.result != expected) {
                            givenMismatches++
                            println("given/ mismatch: expected=$expected; actual=${sample.result}")
                        }
                        println("Sample ${round - WARMUP + 1}: ${variant.label}: ${ms(sample.nanos)} ms")
                    }
                }
            }
        } catch (timeout: WorkerTimeout) {
            // A live worker could distort all later timings; abort the series.
            println("INCOMPLETE BENCHMARK: ${timeout.message}; no median for the incomplete series")
            throw timeout
        }

        fun median(variant: Variant): Long = samples.getValue(variant).sorted()[SAMPLES / 2]
        for (variant in variants) {
            val values = samples.getValue(variant)
            println("${variant.label}: ${values.joinToString(" ") { ms(it) }} ms; " +
                "median=${ms(median(variant))}; min=${ms(values.min())}; max=${ms(values.max())}")
        }
        println("given/ incorrect measured results: $givenMismatches/$SAMPLES")
        val given = median(Variant.GIVEN_8).toDouble()
        val fixed = median(Variant.FIXED_8).toDouble()
        println("Time change: ${format((fixed - given) / given * 100)}%")
        println("Fixed speedup (1/8 threads): ${format(median(Variant.FIXED_1) / fixed)}x")
    }

    private fun measure(
        chunks: List<List<Pair<String, Int>>>,
        record: (String, Int) -> Unit,
        snapshot: () -> Result
    ): Sample {
        val error = AtomicReference<Throwable?>(null)
        // Time worker creation, processing, joining and snapshot, not input or assertions.
        val start = System.nanoTime()
        val workers = chunks.map { chunk ->
            thread(isDaemon = true) {
                try {
                    for ((path, lines) in chunk) record(path, lines)
                } catch (failure: Throwable) {
                    error.compareAndSet(null, failure)
                }
            }
        }
        val deadline = start + TimeUnit.SECONDS.toNanos(30)
        for (worker in workers) {
            val remaining = deadline - System.nanoTime()
            if (remaining > 0) worker.join(TimeUnit.NANOSECONDS.toMillis(remaining).coerceAtLeast(1))
            if (worker.isAlive) {
                workers.forEach { it.interrupt() }
                throw WorkerTimeout("Workers did not finish within 30 seconds")
            }
        }
        error.get()?.let { throw it }
        val result = snapshot()
        return Sample(System.nanoTime() - start, result)
    }

    private fun cpuModel(): String =
        System.getenv("PROCESSOR_IDENTIFIER") ?: runCatching {
            File("/proc/cpuinfo").useLines { lines ->
                lines.firstOrNull { it.startsWith("model name") }?.substringAfter(':')?.trim()
            }
        }.getOrNull() ?: "not reported"

    private fun ms(nanos: Long): String = format(nanos / 1_000_000.0)
    private fun format(value: Double): String = String.format(Locale.ROOT, "%.3f", value)

    private class WorkerTimeout(message: String) : RuntimeException(message)

    private companion object {
        const val WARMUP = 5
        const val SAMPLES = 5
    }
}
