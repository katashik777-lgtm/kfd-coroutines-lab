package lab.fixed

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.launch

data class FileEntry(val path: String, val lines: Int)

data class FilePage(val entries: List<FileEntry>, val nextPage: Int?)

class PageLoadException(val page: Int) : RuntimeException("Failed to load page $page")

class PageClient(
    private val pages: Map<Int, FilePage> = defaultPages()
) {
    private val _requestedPages = mutableListOf<Int>()
    val requestedPages: List<Int> get() = _requestedPages.toList()

    private var failOnPage: Int? = null
    private var pauseOnPage: Int? = null
    private var onPauseRequested: CompletableDeferred<Unit>? = null
    private var pauseResumeGate: CompletableDeferred<Unit>? = null

    fun failOnPage(page: Int) {
        failOnPage = page
    }

    fun pauseOnPage(
        page: Int,
        onRequested: CompletableDeferred<Unit>,
        resumeGate: CompletableDeferred<Unit>
    ) {
        pauseOnPage = page
        onPauseRequested = onRequested
        pauseResumeGate = resumeGate
    }

    fun clearControls() {
        failOnPage = null
        pauseOnPage = null
        onPauseRequested = null
        pauseResumeGate = null
    }

    suspend fun loadPage(number: Int): FilePage {
        _requestedPages.add(number)
        if (number == failOnPage) {
            throw PageLoadException(number)
        }
        if (number == pauseOnPage) {
            onPauseRequested?.complete(Unit)
            pauseResumeGate?.await()
        }
        return pages[number] ?: error("Unknown page: $number")
    }

    companion object {
        fun defaultPages(): Map<Int, FilePage> = mapOf(
            1 to FilePage(
                entries = listOf(
                    FileEntry("README.md", 30),
                    FileEntry("src/Main.kt", 12)
                ),
                nextPage = 2
            ),
            2 to FilePage(
                entries = listOf(
                    FileEntry("src/Parser.kt", 7),
                    FileEntry("logo.svg", 40),
                    FileEntry("src/Report.kt", 5)
                ),
                nextPage = 3
            ),
            3 to FilePage(
                entries = listOf(
                    FileEntry("src/Cache.kt", 9),
                    FileEntry("notes.txt", 4)
                ),
                nextPage = null
            )
        )
    }
}

fun fileEntriesFlow(client: PageClient, startPage: Int = 1): Flow<FileEntry> = flow {
    var currentPage: Int? = startPage
    while (currentPage != null) {
        val page = client.loadPage(currentPage)
        for (entry in page.entries) {
            emit(entry)
        }
        currentPage = page.nextPage
    }
}

enum class ImportStatus {
    IDLE,
    IN_PROGRESS,
    COMPLETED,
    FAILED,
    CANCELLED
}

data class ImportProgress(
    val status: ImportStatus,
    val filesCount: Int,
    val totalLines: Long,
    val failedPage: Int? = null
)

class FileImporter(
    private val client: PageClient,
    private val extension: String,
    private val limit: Int
) {
    init {
        require(limit > 0) { "Limit must be positive, got $limit" }
    }

    private var indexer = Indexer()
    private var nextResumePage: Int? = null

    private val _progress = MutableStateFlow(
        ImportProgress(status = ImportStatus.IDLE, filesCount = 0, totalLines = 0L, failedPage = null)
    )
    val progress: StateFlow<ImportProgress> = _progress.asStateFlow()

    fun start(scope: CoroutineScope): Job {
        indexer = Indexer()
        nextResumePage = null
        _progress.value = ImportProgress(
            status = ImportStatus.IN_PROGRESS,
            filesCount = 0,
            totalLines = 0L,
            failedPage = null
        )
        return runImport(scope, startPage = 1, remainingLimit = limit)
    }

    fun resume(scope: CoroutineScope): Job {
        val resumePage = nextResumePage ?: error("No failed page to resume from")
        val snap = indexer.snapshot()
        val alreadyProcessed = snap.filesByExtension.values.sum()
        val remaining = limit - alreadyProcessed
        _progress.value = ImportProgress(
            status = ImportStatus.IN_PROGRESS,
            filesCount = alreadyProcessed,
            totalLines = snap.totalLines,
            failedPage = null
        )
        return runImport(scope, startPage = resumePage, remainingLimit = remaining)
    }

    fun currentStats(): Stats = indexer.snapshot()

    private fun runImport(scope: CoroutineScope, startPage: Int, remainingLimit: Int): Job {
        var currentPage: Int? = startPage
        return scope.launch {
            try {
                if (remainingLimit > 0) {
                    val trackedFlow = flow {
                        var pageNum: Int? = startPage
                        while (pageNum != null) {
                            currentPage = pageNum
                            val page = client.loadPage(pageNum)
                            for (entry in page.entries) {
                                emit(entry)
                            }
                            pageNum = page.nextPage
                        }
                    }
                    trackedFlow
                        .filter { it.path.substringAfterLast('.', "") == extension }
                        .take(remainingLimit)
                        .collect { entry ->
                            currentCoroutineContext().ensureActive()
                            indexer.record(entry.path, entry.lines)
                            val snap = indexer.snapshot()
                            _progress.value = ImportProgress(
                                status = ImportStatus.IN_PROGRESS,
                                filesCount = snap.filesByExtension.values.sum(),
                                totalLines = snap.totalLines,
                                failedPage = null
                            )
                        }
                }
                val snap = indexer.snapshot()
                nextResumePage = null
                _progress.value = ImportProgress(
                    status = ImportStatus.COMPLETED,
                    filesCount = snap.filesByExtension.values.sum(),
                    totalLines = snap.totalLines,
                    failedPage = null
                )
            } catch (e: CancellationException) {
                val snap = indexer.snapshot()
                nextResumePage = null
                _progress.value = ImportProgress(
                    status = ImportStatus.CANCELLED,
                    filesCount = snap.filesByExtension.values.sum(),
                    totalLines = snap.totalLines,
                    failedPage = null
                )
                throw e
            } catch (e: Throwable) {
                val snap = indexer.snapshot()
                nextResumePage = currentPage
                _progress.value = ImportProgress(
                    status = ImportStatus.FAILED,
                    filesCount = snap.filesByExtension.values.sum(),
                    totalLines = snap.totalLines,
                    failedPage = currentPage
                )
            }
        }
    }
}
