package dev.hossain.codematex.data.local

import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import dev.hossain.codematex.data.model.TutorPersona
import dev.hossain.codematex.data.repository.UserPreferencesStoreImpl
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Instrumentation tests verifying real Android SQLite ([SessionDatabase]) and [DataStore]
 * ([UserPreferencesStoreImpl]) persistence.
 */
@RunWith(AndroidJUnit4::class)
class PersistenceIntegrationTest {
    private lateinit var context: Context
    private lateinit var database: SessionDatabase

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        database =
            Room
                .inMemoryDatabaseBuilder(context, SessionDatabase::class.java)
                .build()
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun sessionDaoPersistsCompactionMetadataAndCascadeDeletesMessages() =
        runBlocking {
            val sessionDao = database.sessionDao()
            val session =
                SessionEntity(
                    id = "s-compact",
                    topic = "kotlin",
                    title = "Coroutines",
                    summary = "Discussed coroutines",
                    messageCount = 2,
                    lastActiveAt = 1000L,
                    modelUsed = "gemma",
                    compactedSummary = "Summary of turns 1-2",
                    compactedAfterMessageId = "m2",
                )
            val messages =
                listOf(
                    MessageEntity(
                        sessionId = "s-compact",
                        messageId = "m1",
                        type = "user",
                        content = "What is launch?",
                        timestamp = 100L,
                        orderIndex = 0,
                    ),
                    MessageEntity(
                        sessionId = "s-compact",
                        messageId = "m2",
                        type = "agent",
                        content = "launch starts a coroutine.",
                        timestamp = 200L,
                        orderIndex = 1,
                    ),
                )

            sessionDao.replaceSession(session, messages)

            val loadedSession = sessionDao.getSessionById("s-compact").first()
            assertThat(loadedSession?.compactedSummary).isEqualTo("Summary of turns 1-2")
            assertThat(loadedSession?.compactedAfterMessageId).isEqualTo("m2")
            assertThat(sessionDao.getMessages("s-compact")).hasSize(2)

            sessionDao.deleteSession("s-compact")
            assertThat(sessionDao.getMessages("s-compact")).isEmpty()
        }

    @Test
    fun lessonProgressDaoPersistsLessonStatus() =
        runBlocking {
            val dao = database.lessonProgressDao()
            dao.upsert(
                LessonProgressEntity(
                    lessonId = "kotlin-tour-1",
                    courseId = "kotlin-tour-beginner",
                    status = "COMPLETED",
                    lastOpenedAt = 5000L,
                ),
            )

            val entries = dao.observeCourseProgress("kotlin-tour-beginner").first()
            assertThat(entries).hasSize(1)
            assertThat(entries.first().status).isEqualTo("COMPLETED")
        }

    @Test
    fun userPreferencesStorePersistsAutoSummarizeAndPersonaToDisk() =
        runBlocking {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val prefsFile = File(context.filesDir, "test_prefs_${System.nanoTime()}.preferences_pb")
            try {
                val dataStore =
                    PreferenceDataStoreFactory.create(
                        scope = scope,
                        produceFile = { prefsFile },
                    )
                val store = UserPreferencesStoreImpl(dataStore)

                // Default auto-summarize is true
                assertThat(store.isAutoSummarizeEnabled()).isTrue()

                store.setAutoSummarizeEnabled(false)
                store.setSelectedPersona(TutorPersona.INTERVIEW_COACH)
                store.setRamEvictionMinutes(10)

                assertThat(store.isAutoSummarizeEnabled()).isFalse()
                assertThat(store.getSelectedPersona()).isEqualTo(TutorPersona.INTERVIEW_COACH)
                assertThat(store.getRamEvictionMinutes()).isEqualTo(10)
            } finally {
                scope.cancel()
                prefsFile.delete()
            }
        }
}
