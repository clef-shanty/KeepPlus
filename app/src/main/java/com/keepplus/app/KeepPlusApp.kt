package com.keepplus.app

import android.app.Application
import androidx.room.Room
import androidx.work.Configuration
import com.keepplus.app.data.AppDatabase
import com.keepplus.app.data.AttachmentStore
import com.keepplus.app.data.MIGRATION_1_2
import com.keepplus.app.data.NoteRepository
import com.keepplus.app.reminders.Reminders
import com.keepplus.app.sync.Backup
import com.keepplus.app.sync.SyncManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import java.io.File

class KeepPlusApp : Application(), Configuration.Provider {
    // WorkManager starts when first used rather than with the app.
    override val workManagerConfiguration = Configuration.Builder().build()

    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    val repository: NoteRepository by lazy {
        NoteRepository(
            Room.databaseBuilder(this, AppDatabase::class.java, "keepplus.db").addMigrations(MIGRATION_1_2).build(),
            scope,
            AttachmentStore(File(filesDir, "attachments")),
        )
    }
    val sync by lazy { SyncManager(this, repository, scope) }
    val backup by lazy { Backup(repository, cacheDir) }
    val reminders by lazy { Reminders(this, repository) }

    override fun onCreate() {
        super.onCreate()
        repository.cleanUp()
        reminders.watch(scope)
    }
}
