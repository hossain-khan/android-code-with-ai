package dev.hossain.codematex.work

import android.app.NotificationManager
import android.content.Context
import android.util.Log
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.Configuration
import androidx.work.NetworkType
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.WorkManagerTestInitHelper
import com.google.common.truth.Truth.assertThat
import dev.hossain.codematex.data.repository.ModelDownloadPreferences
import dev.hossain.codematex.data.repository.ModelDownloadTrackerImpl
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Instrumentation tests verifying Android [NotificationChannel] registration and [WorkManager]
 * download scheduling/cancellation on a real Android runtime.
 */
@RunWith(AndroidJUnit4::class)
class ModelDownloadWorkerIntegrationTest {
    private lateinit var context: Context
    private lateinit var workManager: WorkManager

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        val config =
            Configuration
                .Builder()
                .setMinimumLoggingLevel(Log.DEBUG)
                .build()
        WorkManagerTestInitHelper.initializeTestWorkManager(context, config)
        workManager = WorkManager.getInstance(context)
    }

    @Test
    fun notificationChannelsAreRegisteredOnAppStartup() {
        val notificationManager = context.getSystemService(NotificationManager::class.java)
        val progressChannel = notificationManager.getNotificationChannel(ModelDownloadWorker.CHANNEL_ID_DOWNLOAD_PROGRESS)
        val statusChannel = notificationManager.getNotificationChannel(ModelDownloadWorker.CHANNEL_ID_DOWNLOAD_COMPLETE)

        assertThat(progressChannel).isNotNull()
        assertThat(statusChannel).isNotNull()
        assertThat(statusChannel.name.toString()).isEqualTo("Model Download Status")
    }

    @Test
    fun enqueueAndCancelDownloadRespectsWifiPreferenceAndCancelsUniqueWork() =
        runBlocking {
            val prefs = FakeDownloadPrefs(wifiOnly = true)
            val tracker = ModelDownloadTrackerImpl(context, workManager, prefs)
            val modelId = "test/model-wifi"

            tracker.enqueueDownload(
                modelId = modelId,
                urls = listOf("https://example.com/model.litertlm"),
                path = "${context.filesDir}/model.litertlm",
                modelName = "Test Model",
            )

            val enqueued = awaitWorkInfo(modelId) { it.state == WorkInfo.State.ENQUEUED }
            assertThat(enqueued.state).isEqualTo(WorkInfo.State.ENQUEUED)
            assertThat(enqueued.constraints.requiredNetworkType).isEqualTo(NetworkType.UNMETERED)

            tracker.cancelDownload(modelId)

            val cancelled = awaitWorkInfo(modelId) { it.state == WorkInfo.State.CANCELLED }
            assertThat(cancelled.state).isEqualTo(WorkInfo.State.CANCELLED)
        }

    @Test
    fun enqueueDownloadUsesConnectedNetworkWhenWifiOnlyIsDisabled() =
        runBlocking {
            val prefs = FakeDownloadPrefs(wifiOnly = false)
            val tracker = ModelDownloadTrackerImpl(context, workManager, prefs)
            val modelId = "test/model-any-net"

            tracker.enqueueDownload(
                modelId = modelId,
                urls = listOf("https://example.com/model.litertlm"),
                path = "${context.filesDir}/model2.litertlm",
                modelName = "Test Model 2",
            )

            val enqueued = awaitWorkInfo(modelId) { it.state == WorkInfo.State.ENQUEUED }
            assertThat(enqueued.constraints.requiredNetworkType).isEqualTo(NetworkType.CONNECTED)
        }

    private suspend fun awaitWorkInfo(
        modelId: String,
        predicate: (WorkInfo) -> Boolean,
    ): WorkInfo =
        withTimeout(10_000L) {
            val matchingList =
                workManager
                    .getWorkInfosForUniqueWorkFlow(modelId)
                    .first { infos -> infos.firstOrNull()?.let(predicate) == true }
            matchingList.first()
        }

    private class FakeDownloadPrefs(
        wifiOnly: Boolean,
    ) : ModelDownloadPreferences {
        private val flow = MutableStateFlow(wifiOnly)
        override val downloadOverWifiOnlyFlow: Flow<Boolean> = flow

        override suspend fun getDownloadOverWifiOnly(): Boolean = flow.value

        override suspend fun setDownloadOverWifiOnly(enabled: Boolean) {
            flow.value = enabled
        }
    }
}
