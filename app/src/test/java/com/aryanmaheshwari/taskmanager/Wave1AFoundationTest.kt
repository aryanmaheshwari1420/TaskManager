package com.aryanmaheshwari.taskmanager

import androidx.sqlite.db.SupportSQLiteDatabase
import com.aryanmaheshwari.taskmanager.data.local.GeneratedTask
import com.aryanmaheshwari.taskmanager.data.local.TaskDatabase
import com.aryanmaheshwari.taskmanager.data.remote.GeminiApiService
import com.aryanmaheshwari.taskmanager.data.remote.GeminiService
import com.aryanmaheshwari.taskmanager.data.repository.AiTaskRepository
import com.aryanmaheshwari.taskmanager.utils.AudioRecorder
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.HttpException
import retrofit2.Response
import retrofit2.http.Header
import retrofit2.http.Query
import java.io.File
import java.lang.reflect.Proxy
import java.net.SocketTimeoutException
import java.net.UnknownHostException

class Wave1AFoundationTest {

    private class FakeGeminiService(
        private val onAudio: (File) -> GeneratedTask
    ) : GeminiService(apiKey = "test-key") {
        override suspend fun generateTaskFromAudio(audioFile: File): GeneratedTask = onAudio(audioFile)
    }

    private fun createTempAudioFile(content: ByteArray = "fake-m4a-data".toByteArray()): File {
        val file = File.createTempFile("test_voice_", ".m4a")
        file.writeBytes(content)
        file.deleteOnExit()
        return file
    }

    @Test
    fun audioGeneration_failure_preservesAudioFileForRetry(): Unit = runBlocking {
        val audioFile = createTempAudioFile()
        val repo = AiTaskRepository(FakeGeminiService { throw SocketTimeoutException("timeout") })

        val result = repo.generateTaskFromAudio(audioFile)

        assertTrue("Expected failure on timeout", result.isFailure)
        assertTrue("Audio file must be preserved on transient failure", audioFile.exists())
        audioFile.delete()
    }

    @Test
    fun audioGeneration_http503_preservesAudioFileAndMapsMessage(): Unit = runBlocking {
        val audioFile = createTempAudioFile()
        val errorResponse = Response.error<Any>(
            503,
            "Service Unavailable".toResponseBody("text/plain".toMediaType())
        )
        val repo = AiTaskRepository(FakeGeminiService { throw HttpException(errorResponse) })

        val result = repo.generateTaskFromAudio(audioFile)

        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull()?.message?.contains("high demand") == true)
        assertTrue("Audio file must be preserved on HTTP 503", audioFile.exists())
        audioFile.delete()
    }

    @Test
    fun audioGeneration_unknownHost_preservesAudioFile(): Unit = runBlocking {
        val audioFile = createTempAudioFile()
        val repo = AiTaskRepository(FakeGeminiService { throw UnknownHostException("offline") })

        val result = repo.generateTaskFromAudio(audioFile)

        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull()?.message?.contains("No internet") == true)
        assertTrue("Audio file must be preserved when offline", audioFile.exists())
        audioFile.delete()
    }

    @Test
    fun audioGeneration_success_deletesAudioFileByDefault(): Unit = runBlocking {
        val audioFile = createTempAudioFile()
        val expected = GeneratedTask(
            title = "Dentist Appointment",
            description = "Bring reports",
            priority = "HIGH",
            category = null,
            dueDate = "Tomorrow 5 PM",
            checklist = emptyList(),
            transcript = "Kal 5 baje dentist hai"
        )
        val repo = AiTaskRepository(FakeGeminiService { expected })

        val result = repo.generateTaskFromAudio(audioFile)

        assertTrue("Expected success", result.isSuccess)
        assertEquals(expected, result.getOrNull())
        assertFalse("Audio file should be cleaned up after success", audioFile.exists())
    }

    @Test
    fun audioGeneration_emptyFile_deletesAndFails(): Unit = runBlocking {
        val audioFile = createTempAudioFile(ByteArray(0))
        val repo = AiTaskRepository(FakeGeminiService { error("Should not be called") })

        val result = repo.generateTaskFromAudio(audioFile)

        assertTrue(result.isFailure)
        assertFalse("Empty 0-byte audio file should be deleted", audioFile.exists())
    }

    @Test
    fun geminiApiService_passesApiKeyViaHeaderNotQueryParam() {
        val method = GeminiApiService::class.java.declaredMethods.first { it.name == "generateContent" }
        val paramAnnotations = method.parameterAnnotations
        val firstParamAnnotations = paramAnnotations[0]

        val headerAnnotation = firstParamAnnotations.filterIsInstance<Header>().firstOrNull()
        val queryAnnotation = firstParamAnnotations.filterIsInstance<Query>().firstOrNull()

        assertEquals("x-goog-api-key", headerAnnotation?.value)
        assertEquals(null, queryAnnotation)
    }

    @Test
    fun migration1To2_idempotentlyCreatesChecklistTableIndexAndAiSnapshotTable() {
        val executedSql = mutableListOf<String>()
        val fakeDb = Proxy.newProxyInstance(
            SupportSQLiteDatabase::class.java.classLoader,
            arrayOf(SupportSQLiteDatabase::class.java)
        ) { _, method, args ->
            if (method.name == "execSQL" && args != null && args.isNotEmpty()) {
                executedSql.add(args[0] as String)
            }
            null
        } as SupportSQLiteDatabase

        TaskDatabase.MIGRATION_1_2.migrate(fakeDb)

        assertEquals(3, executedSql.size)
        assertTrue(
            "Expected idempotent checklist_item_table creation",
            executedSql[0].contains("CREATE TABLE IF NOT EXISTS `checklist_item_table`") &&
                executedSql[0].contains("FOREIGN KEY(`taskId`) REFERENCES `task_table`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE")
        )
        assertTrue(
            "Expected idempotent taskId index creation",
            executedSql[1].contains("CREATE INDEX IF NOT EXISTS `index_checklist_item_table_taskId` ON `checklist_item_table` (`taskId`)")
        )
        assertTrue(
            "Expected idempotent ai_snapshot_table creation",
            executedSql[2].contains("CREATE TABLE IF NOT EXISTS `ai_snapshot_table`")
        )
    }

    @Test
    fun audioRecorder_enforces60SecondMaxDurationCap() {
        assertEquals(60_000, AudioRecorder.MAX_RECORDING_DURATION_MS)
    }
}
