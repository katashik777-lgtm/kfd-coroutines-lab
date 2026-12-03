package lab.proof

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import lab.fixed.FileEntry
import lab.fixed.FileImporter
import lab.fixed.FilePage
import lab.fixed.ImportProgress
import lab.fixed.ImportStatus
import lab.fixed.PageClient
import lab.fixed.fileEntriesFlow
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class FlowImporterTest {

    @Test
    fun loadPageTwoReturnsExpectedEntriesAndLogsOnlyPageTwo() = runBlocking {
        val client = PageClient()
        val page = client.loadPage(2)

        assertEquals(
            listOf(
                FileEntry("src/Parser.kt", 7),
                FileEntry("logo.svg", 40),
                FileEntry("src/Report.kt", 5)
            ),
            page.entries
        )
        assertEquals(3, page.nextPage)
        assertEquals(listOf(2), client.requestedPages)
    }

    @Test
    fun coldFlowDoesNotLoadBeforeCollectionAndRestartsOnSecondCollection() = runBlocking {
        val client = PageClient()
        val flow = fileEntriesFlow(client)

        assertEquals(emptyList<Int>(), client.requestedPages)

        val firstRun = flow.take(2).toList()
        assertEquals(2, firstRun.size)
        assertEquals(listOf(1), client.requestedPages)

        val secondRun = flow.take(1).toList()
        assertEquals(listOf(FileEntry("README.md", 30)), secondRun)
        assertEquals(listOf(1, 1), client.requestedPages)
    }

    @Test
    fun importsThreeKtFilesAndStopsBeforePageThree() = runBlocking {
        val client = PageClient()
        val importer = FileImporter(client, extension = "kt", limit = 3)

        val job = importer.start(this)
        job.join()

        assertEquals(
            ImportProgress(ImportStatus.COMPLETED, filesCount = 3, totalLines = 24L, failedPage = null),
            importer.progress.value
        )
        assertEquals(listOf(1, 2), client.requestedPages)
        val stats = importer.currentStats()
        assertEquals(24L, stats.totalLines)
        assertEquals(mapOf("kt" to 3), stats.filesByExtension)
    }

    @Test
    fun importsZeroJavaFilesAndReadsAllPages() = runBlocking {
        val client = PageClient()
        val importer = FileImporter(client, extension = "java", limit = 3)

        val job = importer.start(this)
        job.join()

        assertEquals(
            ImportProgress(ImportStatus.COMPLETED, filesCount = 0, totalLines = 0L, failedPage = null),
            importer.progress.value
        )
        assertEquals(listOf(1, 2, 3), client.requestedPages)
    }

    @Test
    fun lateSubscriberSeesInProgressSnapshotDuringPageTwoWait() = runBlocking {
        val client = PageClient()
        val requestedSignal = CompletableDeferred<Unit>()
        val resumeGate = CompletableDeferred<Unit>()
        client.pauseOnPage(2, requestedSignal, resumeGate)

        val importer = FileImporter(client, extension = "kt", limit = 3)
        val job = importer.start(this)

        requestedSignal.await()

        val observedDuringPause = importer.progress.first()
        assertEquals(
            ImportProgress(ImportStatus.IN_PROGRESS, filesCount = 1, totalLines = 12L, failedPage = null),
            observedDuringPause
        )

        resumeGate.complete(Unit)
        job.join()

        assertEquals(
            ImportProgress(ImportStatus.COMPLETED, filesCount = 3, totalLines = 24L, failedPage = null),
            importer.progress.value
        )
        assertEquals(listOf(1, 2), client.requestedPages)
    }

    @Test
    fun pageTwoFailureSetsFailedStatusAndPreservesPartialProgress() = runBlocking {
        val client = PageClient()
        client.failOnPage(2)

        val importer = FileImporter(client, extension = "kt", limit = 3)
        val job = importer.start(this)
        job.join()

        assertEquals(
            ImportProgress(ImportStatus.FAILED, filesCount = 1, totalLines = 12L, failedPage = 2),
            importer.progress.value
        )
        assertEquals(listOf(1, 2), client.requestedPages)
    }

    @Test
    fun cancellationDuringPageTwoWaitSetsCancelledStatusAndJobIsCancelled() = runBlocking {
        val client = PageClient()
        val requestedSignal = CompletableDeferred<Unit>()
        val resumeGate = CompletableDeferred<Unit>()
        client.pauseOnPage(2, requestedSignal, resumeGate)

        val importer = FileImporter(client, extension = "kt", limit = 3)
        val job = importer.start(this)

        requestedSignal.await()
        job.cancel()
        job.join()

        assertTrue(job.isCancelled)
        assertEquals(
            ImportProgress(ImportStatus.CANCELLED, filesCount = 1, totalLines = 12L, failedPage = null),
            importer.progress.value
        )
        assertEquals(listOf(1, 2), client.requestedPages)
    }

    @Test
    fun resumeAfterPageTwoFailureCompletesWithTotal24Lines() = runBlocking {
        val client = PageClient()
        client.failOnPage(2)

        val importer = FileImporter(client, extension = "kt", limit = 3)
        val firstJob = importer.start(this)
        firstJob.join()

        assertEquals(ImportStatus.FAILED, importer.progress.value.status)

        client.clearControls()
        val resumeJob = importer.resume(this)
        resumeJob.join()

        assertEquals(
            ImportProgress(ImportStatus.COMPLETED, filesCount = 3, totalLines = 24L, failedPage = null),
            importer.progress.value
        )
        assertEquals(listOf(1, 2, 2), client.requestedPages)
    }

    @Test
    fun restartAfterInterruptionStartsFreshWithoutAddingPreviousLines() = runBlocking {
        val client = PageClient()
        client.failOnPage(2)

        val importer = FileImporter(client, extension = "kt", limit = 3)
        importer.start(this).join()
        assertEquals(ImportStatus.FAILED, importer.progress.value.status)

        client.clearControls()
        val restartedImporter = FileImporter(client, extension = "kt", limit = 3)
        restartedImporter.start(this).join()

        assertEquals(
            ImportProgress(ImportStatus.COMPLETED, filesCount = 3, totalLines = 24L, failedPage = null),
            restartedImporter.progress.value
        )
        assertEquals(listOf(1, 2, 1, 2), client.requestedPages)
    }

    @Test
    fun customPagesWithOnlyTwoKtFilesAndLimitThree() = runBlocking {
        val customPages = mapOf(
            1 to FilePage(
                entries = listOf(FileEntry("docs/intro.md", 20), FileEntry("src/Alpha.kt", 10)),
                nextPage = 2
            ),
            2 to FilePage(
                entries = listOf(FileEntry("config.json", 14), FileEntry("notes.txt", 6)),
                nextPage = 3
            ),
            3 to FilePage(
                entries = listOf(FileEntry("src/Beta.kt", 15), FileEntry("README.md", 8)),
                nextPage = null
            )
        )
        val client = PageClient(customPages)
        val importer = FileImporter(client, extension = "kt", limit = 3)

        importer.start(this).join()

        assertEquals(
            ImportProgress(ImportStatus.COMPLETED, filesCount = 2, totalLines = 25L, failedPage = null),
            importer.progress.value
        )
        assertEquals(listOf(1, 2, 3), client.requestedPages)
    }
}
