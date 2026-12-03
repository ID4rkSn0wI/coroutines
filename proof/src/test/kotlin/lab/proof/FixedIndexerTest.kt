package lab.proof

import lab.fixed.Indexer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import kotlin.concurrent.thread

class FixedIndexerTest {
    @Test
    fun concurrentRecordsMatchSequentialReference() {
        val input = List(1_000) { i ->
            val extension = listOf("kt", "java", "md", "kts")[i % 4]
            "src/File$i.$extension" to (i % 17 + 1)
        }
        val expectedLines = input.sumOf { it.second.toLong() }
        val expectedFiles = input.groupingBy { it.first.substringAfterLast('.') }.eachCount()
        val indexer = Indexer()

        // All workers share one indexer; joining publishes their completed work.
        val workers = input.chunked(250).map { chunk ->
            thread {
                for ((path, lines) in chunk) indexer.record(path, lines)
            }
        }
        workers.forEach { it.join() }

        val actual = indexer.snapshot()
        assertEquals(expectedLines, actual.totalLines)
        assertEquals(expectedFiles, actual.filesByExtension)
    }
}
