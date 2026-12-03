package lab.fixed

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

enum class ImportStatus {
    READY, RUNNING, DONE, ERROR, CANCELLED
}

data class ImportProgress(
    val status: ImportStatus,
    val files: Int,
    val totalLines: Long,
    val failedPage: Int? = null
)

class FileImport(
    private val client: PageClient,
    private val extension: String,
    private val limit: Int
) {
    init {
        require(limit > 0) { "Limit must be positive" }
    }

    private val indexer = Indexer()
    private val runLock = Mutex()
    private val mutableProgress = MutableStateFlow(ImportProgress(ImportStatus.READY, 0, 0))
    val progress: StateFlow<ImportProgress> = mutableProgress.asStateFlow()

    // The caller runs this function in a coroutine and can cancel that coroutine.
    suspend fun start() = runLock.withLock {
        check(progress.value.status == ImportStatus.READY) { "Import has already started" }
        importFrom(1)
    }

    suspend fun resume() = runLock.withLock {
        check(progress.value.status == ImportStatus.ERROR) { "Only a failed import can resume" }
        importFrom(checkNotNull(progress.value.failedPage))
    }

    // A restart keeps the client, but creates a new indexer and progress state.
    fun restart(): FileImport = FileImport(client, extension, limit)

    private suspend fun importFrom(startPage: Int) {
        publish(ImportStatus.RUNNING)
        try {
            // After an error, count only the files still needed to reach the original limit.
            val remaining = limit - progress.value.files
            if (remaining > 0) {
                client.files(startPage)
                    .filter { it.path.substringAfterLast('.') == extension }
                    .take(remaining)
                    .collect { file ->
                        currentCoroutineContext().ensureActive()
                        indexer.record(file.path, file.lines)
                        publish(ImportStatus.RUNNING)
                    }
            }
            currentCoroutineContext().ensureActive()
            publish(ImportStatus.DONE)
        } catch (failure: PageLoadException) {
            publish(ImportStatus.ERROR, failure.page)
        } catch (cancelled: CancellationException) {
            publish(ImportStatus.CANCELLED)
            // Keep the partial result, but do not turn cancellation into a normal return.
            throw cancelled
        }
    }

    private fun publish(status: ImportStatus, failedPage: Int? = null) {
        val stats = indexer.snapshot()
        mutableProgress.value = ImportProgress(
            status, stats.filesByExtension.values.sum(), stats.totalLines, failedPage
        )
    }
}
