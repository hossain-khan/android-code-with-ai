package dev.hossain.codematex.data.repository

import androidx.work.Data
import androidx.work.WorkInfo
import dev.hossain.codematex.work.ModelDownloadWorker
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import java.util.UUID

/**
 * In-memory fake of [ModelDownloadTracker] for unit tests.
 */
class FakeModelDownloadTracker : ModelDownloadTracker {
    private val workInfoFlows = mutableMapOf<String, MutableStateFlow<List<WorkInfo>>>()
    val enqueuedDownloads = mutableListOf<Triple<String, String, String>>()
    val enqueuedMultiUrlDownloads = mutableListOf<Triple<String, List<String>, String>>()
    val enqueuedRequests = mutableListOf<DownloadRequest>()
    val cancelledDownloads = mutableListOf<String>()

    data class DownloadRequest(
        val modelId: String,
        val urls: List<String>,
        val path: String,
        val expectedSha256: String?,
        val modelName: String? = null,
    )

    override fun getWorkInfoFlow(modelId: String): Flow<List<WorkInfo>> = workInfoFlows.getOrPut(modelId) { MutableStateFlow(emptyList()) }

    override suspend fun enqueueDownload(
        modelId: String,
        urls: List<String>,
        path: String,
        expectedSha256: String?,
        modelName: String?,
    ) {
        enqueuedRequests += DownloadRequest(modelId, urls, path, expectedSha256, modelName)
        enqueuedMultiUrlDownloads += Triple(modelId, urls, path)
        enqueuedDownloads += Triple(modelId, urls.firstOrNull() ?: "", path)
    }

    override suspend fun enqueueDownload(
        modelId: String,
        url: String,
        path: String,
        expectedSha256: String?,
        modelName: String?,
    ) {
        enqueueDownload(modelId, listOf(url), path, expectedSha256, modelName)
    }

    override fun cancelDownload(modelId: String) {
        cancelledDownloads += modelId
    }

    /**
     * Emits a [WorkInfo] list for [modelId] so that [getWorkInfoFlow] collectors
     * observe the new state.
     */
    fun emitWorkInfo(
        modelId: String,
        workInfos: List<WorkInfo>,
    ) {
        workInfoFlows.getOrPut(modelId) { MutableStateFlow(emptyList()) }.value = workInfos
    }

    /**
     * Convenience helper to emit a single RUNNING [WorkInfo] with the given progress.
     */
    fun emitProgress(
        modelId: String,
        progress: Int,
        totalBytes: Long = 0L,
    ) {
        val data =
            Data
                .Builder()
                .putInt(ModelDownloadWorker.KEY_PROGRESS, progress)
                .putLong(ModelDownloadWorker.KEY_TOTAL_BYTES, totalBytes)
                .build()
        val workInfo =
            WorkInfo(
                UUID.randomUUID(),
                WorkInfo.State.RUNNING,
                emptySet<String>(),
                Data.EMPTY,
                data,
                0,
                0,
            )
        emitWorkInfo(modelId, listOf(workInfo))
    }

    fun emitPaused(
        modelId: String,
        progress: Int = 0,
        runAttemptCount: Int = 1,
    ) {
        val progressData = Data.Builder().putInt(ModelDownloadWorker.KEY_PROGRESS, progress).build()
        val workInfo =
            WorkInfo(
                UUID.randomUUID(),
                WorkInfo.State.ENQUEUED,
                emptySet<String>(),
                Data.EMPTY,
                progressData,
                runAttemptCount,
                0,
            )
        emitWorkInfo(modelId, listOf(workInfo))
    }

    fun emitCancelledOutcome(modelId: String) {
        val outputData =
            Data
                .Builder()
                .putString(ModelDownloadWorker.KEY_OUTCOME, ModelDownloadWorker.OUTCOME_CANCELLED)
                .build()
        val workInfo =
            WorkInfo(
                UUID.randomUUID(),
                WorkInfo.State.FAILED,
                emptySet<String>(),
                outputData,
                Data.EMPTY,
                0,
                0,
            )
        emitWorkInfo(modelId, listOf(workInfo))
    }

    /**
     * Convenience helper to emit a single FAILED [WorkInfo] with optional error message.
     */
    fun emitFailed(
        modelId: String,
        errorMessage: String? = null,
    ) {
        val outputData =
            if (errorMessage != null) {
                Data.Builder().putString(ModelDownloadWorker.KEY_ERROR_MESSAGE, errorMessage).build()
            } else {
                Data.EMPTY
            }
        val workInfo =
            WorkInfo(
                UUID.randomUUID(),
                WorkInfo.State.FAILED,
                emptySet<String>(),
                outputData,
                Data.EMPTY,
                0,
                0,
            )
        emitWorkInfo(modelId, listOf(workInfo))
    }
}
