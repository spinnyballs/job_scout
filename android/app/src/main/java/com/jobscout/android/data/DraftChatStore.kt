package com.jobscout.android.data

import android.content.Context
import com.jobscout.android.domain.DraftChatMessage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.File

/** Keeps each job's CV / cover letter chat as a small JSON file in the app's private storage. */
class DraftChatStore(context: Context) {
    private val dir = File(context.applicationContext.filesDir, "draft_chats")
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = false }
    private val serializer = ListSerializer(DraftChatMessage.serializer())

    private fun fileFor(jobId: Long) = File(dir, "job_$jobId.json")

    suspend fun load(jobId: Long): List<DraftChatMessage> = withContext(Dispatchers.IO) {
        val f = fileFor(jobId)
        if (!f.exists()) return@withContext emptyList()
        runCatching { json.decodeFromString(serializer, f.readText()) }.getOrDefault(emptyList())
    }

    suspend fun save(jobId: Long, messages: List<DraftChatMessage>) = withContext(Dispatchers.IO) {
        dir.mkdirs()
        val f = fileFor(jobId)
        if (messages.isEmpty()) {
            f.delete()
        } else {
            val tmp = File(dir, "job_$jobId.json.tmp")
            tmp.writeText(json.encodeToString(serializer, messages))
            tmp.renameTo(f)
        }
    }
}
