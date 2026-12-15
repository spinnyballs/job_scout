package com.jobscout.android.data

import android.content.Context
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.withContext

/**
 * One [JobDatabase] per process, shared by the UI and the background workers.
 *
 * All SQLite work runs on [dispatcher], a single background thread, never on the main
 * thread. One thread keeps writes in the order they were issued (e.g. a swipe followed by
 * its undo) and stops a scan running in a worker from racing the UI's own writes.
 */
object JobStore {

    @Volatile
    private var instance: JobDatabase? = null

    @OptIn(ExperimentalCoroutinesApi::class)
    val dispatcher: CoroutineDispatcher = Dispatchers.IO.limitedParallelism(1)

    fun get(context: Context): JobDatabase =
        instance ?: synchronized(this) {
            instance ?: run {
                val app = context.applicationContext
                JobDatabase(app) { ConfigRepository(app).loadDefaultQaEntries() }.also { instance = it }
            }
        }

    suspend fun <T> use(context: Context, block: JobDatabase.() -> T): T =
        withContext(dispatcher) { get(context).block() }
}
