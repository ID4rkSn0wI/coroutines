package lab.fixed

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import java.io.IOException

data class FileEntry(val path: String, val lines: Int)

data class Page(val files: List<FileEntry>, val nextPage: Int?)

class PageLoadException(val page: Int) : IOException("Could not load page $page")

class PageGate {
    val requested = CompletableDeferred<Unit>()
    val release = CompletableDeferred<Unit>()
}

class PageClient(private val pages: Map<Int, Page> = defaultPages()) {
    private val requests = mutableListOf<Int>()
    val requestedPages: List<Int>
        get() = synchronized(requests) { requests.toList() }

    var failSecondPage = false
    var secondPageGate: PageGate? = null

    suspend fun loadPage(number: Int): Page {
        currentCoroutineContext().ensureActive()
        synchronized(requests) { requests.add(number) }

        if (number == 2) {
            if (failSecondPage) throw PageLoadException(number)

            // Let tests stop this request without using a delay.
            secondPageGate?.let { gate ->
                gate.requested.complete(Unit)
                gate.release.await()
            }
        }

        return pages[number] ?: throw PageLoadException(number)
    }

    fun files(startPage: Int = 1): Flow<FileEntry> = flow {
        // Each collection starts with its own page number.
        var number: Int? = startPage
        while (number != null) {
            val page = loadPage(number)
            for (file in page.files) emit(file)
            number = page.nextPage
        }
    }

    companion object {
        fun defaultPages(): Map<Int, Page> = mapOf(
            1 to Page(
                listOf(FileEntry("README.md", 30), FileEntry("src/Main.kt", 12)), 2
            ),
            2 to Page(
                listOf(
                    FileEntry("src/Parser.kt", 7),
                    FileEntry("logo.svg", 40),
                    FileEntry("src/Report.kt", 5)
                ), 3
            ),
            3 to Page(
                listOf(FileEntry("src/Cache.kt", 9), FileEntry("notes.txt", 4)), null
            )
        )
    }
}
