package lab.proof

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import lab.fixed.FileEntry
import lab.fixed.FileImport
import lab.fixed.ImportProgress
import lab.fixed.ImportStatus
import lab.fixed.Page
import lab.fixed.PageClient
import lab.fixed.PageGate
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotSame
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class FileImportTest {
    @Test
    fun loadsOnlyTheRequestedPage() = scenario {
        val client = PageClient()

        assertEquals(Page(listOf(
            FileEntry("src/Parser.kt", 7),
            FileEntry("logo.svg", 40),
            FileEntry("src/Report.kt", 5)
        ), 3), client.loadPage(2))
        assertEquals(listOf(2), client.requestedPages)
    }

    @Test
    fun flowIsColdAndCanBeCollectedAgain() = scenario {
        val client = PageClient()
        val files = client.files()
        val expected = listOf(
            FileEntry("README.md", 30), FileEntry("src/Main.kt", 12),
            FileEntry("src/Parser.kt", 7), FileEntry("logo.svg", 40),
            FileEntry("src/Report.kt", 5), FileEntry("src/Cache.kt", 9),
            FileEntry("notes.txt", 4)
        )

        assertTrue(client.requestedPages.isEmpty())
        assertEquals(expected, files.toList())
        assertEquals(listOf(1, 2, 3), client.requestedPages)
        assertEquals(expected, files.toList())
        assertEquals(listOf(1, 2, 3, 1, 2, 3), client.requestedPages)
    }

    @Test
    fun stopsAfterThreeKotlinFiles() = scenario {
        val client = PageClient()
        val importer = FileImport(client, "kt", 3)
        assertEquals(ImportProgress(ImportStatus.READY, 0, 0), importer.progress.value)

        importer.start()

        assertProgress(importer, ImportStatus.DONE, 3, 24)
        assertEquals(listOf(1, 2), client.requestedPages)
        println("Normal import: ${importer.progress.value}; pages=${client.requestedPages}")
    }

    @Test
    fun readsAllPagesWhenNoFilesMatch() = scenario {
        val client = PageClient()
        val importer = FileImport(client, "java", 3)

        importer.start()

        assertProgress(importer, ImportStatus.DONE, 0, 0)
        assertEquals(listOf(1, 2, 3), client.requestedPages)
    }

    @Test
    fun lateObserverGetsCurrentProgress() = scenario {
        val gate = PageGate()
        val client = PageClient().apply { secondPageGate = gate }
        val importer = FileImport(client, "kt", 3)
        val job = launch { importer.start() }

        // Wait for the request instead of guessing how long page one takes.
        gate.requested.await()
        assertEquals(ImportProgress(ImportStatus.RUNNING, 1, 12), importer.progress.first())

        gate.release.complete(Unit)
        job.join()
        assertProgress(importer, ImportStatus.DONE, 3, 24)
        assertEquals(listOf(1, 2), client.requestedPages)
    }

    @Test
    fun keepsPartialProgressAfterPageError() = scenario {
        val client = PageClient().apply { failSecondPage = true }
        val importer = FileImport(client, "kt", 3)

        importer.start()

        assertProgress(importer, ImportStatus.ERROR, 1, 12, 2)
        assertEquals(listOf(1, 2), client.requestedPages)
        println("Failed import: ${importer.progress.value}; pages=${client.requestedPages}")
    }

    @Test
    fun cancellationKeepsPartialProgress() = scenario {
        val gate = PageGate()
        val client = PageClient().apply { secondPageGate = gate }
        val importer = FileImport(client, "kt", 3)
        val job = launch { importer.start() }

        gate.requested.await()
        job.cancelAndJoin()
        gate.release.complete(Unit)

        assertTrue(job.isCancelled)
        assertProgress(importer, ImportStatus.CANCELLED, 1, 12)
        assertEquals(listOf(1, 2), client.requestedPages)
    }

    @Test
    fun resumesFromFailedPageWithRemainingLimit() = scenario {
        val client = PageClient().apply { failSecondPage = true }
        val importer = FileImport(client, "kt", 3)
        val progress = importer.progress
        importer.start()
        assertProgress(importer, ImportStatus.ERROR, 1, 12, 2)

        client.failSecondPage = false
        importer.resume()

        assertSame(progress, importer.progress)
        assertProgress(importer, ImportStatus.DONE, 3, 24)
        assertEquals(listOf(1, 2, 2), client.requestedPages)
    }

    @Test
    fun restartAfterErrorDoesNotKeepOldCounts() = scenario {
        val client = PageClient().apply { failSecondPage = true }
        val original = FileImport(client, "kt", 3)
        original.start()
        assertProgress(original, ImportStatus.ERROR, 1, 12, 2)

        client.failSecondPage = false
        val restarted = original.restart()
        assertNotSame(original.progress, restarted.progress)
        assertProgress(restarted, ImportStatus.READY, 0, 0)
        restarted.start()

        assertProgress(original, ImportStatus.ERROR, 1, 12, 2)
        assertProgress(restarted, ImportStatus.DONE, 3, 24)
        assertEquals(listOf(1, 2, 1, 2), client.requestedPages)
    }

    @Test
    fun restartAfterCancellationStartsFromPageOne() = scenario {
        val gate = PageGate()
        val client = PageClient().apply { secondPageGate = gate }
        val original = FileImport(client, "kt", 3)
        val job = launch { original.start() }

        gate.requested.await()
        job.cancelAndJoin()
        assertTrue(job.isCancelled)
        assertProgress(original, ImportStatus.CANCELLED, 1, 12)

        client.secondPageGate = null
        val restarted = original.restart()
        assertProgress(restarted, ImportStatus.READY, 0, 0)
        restarted.start()

        assertProgress(restarted, ImportStatus.DONE, 3, 24)
        assertProgress(original, ImportStatus.CANCELLED, 1, 12)
        assertEquals(listOf(1, 2, 1, 2), client.requestedPages)
    }

    @Test
    fun finishesAtLastPageWhenOnlyTwoFilesMatch() = scenario {
        val client = PageClient(mapOf(
            1 to Page(listOf(FileEntry("A.kt", 4)), 2),
            2 to Page(listOf(FileEntry("README.md", 20)), 3),
            3 to Page(listOf(FileEntry("B.kt", 9)), null)
        ))
        val importer = FileImport(client, "kt", 3)

        importer.start()

        assertProgress(importer, ImportStatus.DONE, 2, 13)
        assertEquals(listOf(1, 2, 3), client.requestedPages)
    }

    private fun assertProgress(
        importer: FileImport,
        status: ImportStatus,
        files: Int,
        lines: Long,
        failedPage: Int? = null
    ) {
        assertEquals(ImportProgress(status, files, lines, failedPage), importer.progress.value)
    }

    private fun scenario(block: suspend CoroutineScope.() -> Unit): Unit = runBlocking {
        withTimeout(5_000) { block() }
    }
}
