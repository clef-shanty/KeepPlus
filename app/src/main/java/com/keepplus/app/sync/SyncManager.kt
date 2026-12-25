package com.keepplus.app.sync

import android.content.Context
import android.net.Uri
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.keepplus.app.KeepPlusApp
import com.keepplus.app.data.Folder
import com.keepplus.app.data.NoteRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

data class SyncStatus(val lastSync: Long? = null, val running: Boolean = false, val error: String? = null)

/** Decides when to sync: often while the app is on screen, and now and then when it is not. */
class SyncManager(
    private val context: Context,
    private val repository: NoteRepository,
    private val scope: CoroutineScope,
) {
    /** By folder id. */
    val status = MutableStateFlow(emptyMap<Long, SyncStatus>())
    private val engine = SyncEngine(repository, { PickedDir(context.contentResolver, Uri.parse(it.uri)) })
    private val lock = Mutex()
    private var watching: Job? = null

    suspend fun syncAll() = withContext(Dispatchers.IO) {
        lock.withLock {
            // Shared folders first: a note moved between folders is then written before it is removed.
            for (folder in repository.locked { repository.dao.folders() }.sortedByDescending { it.shared }) {
                set(folder) { it.copy(running = true) }
                val error = try {
                    engine.sync(folder)
                    null
                } catch (e: CancellationException) {
                    set(folder) { it.copy(running = false) }
                    throw e
                } catch (e: Exception) {
                    e.message ?: "Sync failed"
                }
                set(folder) { SyncStatus(if (error == null) System.currentTimeMillis() else it.lastSync, false, error) }
            }
        }
    }

    private fun set(folder: Folder, change: (SyncStatus) -> SyncStatus) =
        status.update { it + (folder.id to change(it[folder.id] ?: SyncStatus())) }

    fun syncNow() {
        scope.launch { syncAll() }
    }

    /** Runs while the app is visible: soon after each change here, and regularly to catch changes made elsewhere. */
    fun start() {
        watching?.cancel()
        watching = scope.launch {
            combine(repository.notes, repository.folders) { _, folders -> folders.isNotEmpty() }.collectLatest { on ->
                if (on) {
                    delay(SETTLE)
                    while (isActive) {
                        // Outlives this loop, so a new change never stops a sync half way.
                        scope.launch { syncAll() }.join()
                        delay(POLL)
                    }
                }
            }
        }
    }

    fun stop() {
        watching?.cancel()
        scope.launch {
            val work = WorkManager.getInstance(context)
            if (repository.folders.map { it.isNotEmpty() }.first()) {
                work.enqueueUniqueWork("sync-now", ExistingWorkPolicy.REPLACE, OneTimeWorkRequestBuilder<SyncWorker>().build())
                work.enqueueUniquePeriodicWork(
                    "sync", ExistingPeriodicWorkPolicy.KEEP,
                    PeriodicWorkRequestBuilder<SyncWorker>(30, TimeUnit.MINUTES)
                        .setConstraints(Constraints.Builder().setRequiresBatteryNotLow(true).build()).build(),
                )
            } else {
                work.cancelUniqueWork("sync")
            }
        }
    }

    private companion object {
        const val SETTLE = 2_000L
        const val POLL = 30_000L
    }
}

class SyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        (applicationContext as KeepPlusApp).sync.syncAll()
        return Result.success()
    }
}
