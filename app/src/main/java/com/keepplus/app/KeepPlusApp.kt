package com.keepplus.app

import android.app.Application
import androidx.room.Room
import com.keepplus.app.data.AppDatabase
import com.keepplus.app.data.NoteRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

class KeepPlusApp : Application() {
    val repository: NoteRepository by lazy {
        NoteRepository(
            Room.databaseBuilder(this, AppDatabase::class.java, "keepplus.db").build(),
            CoroutineScope(SupervisorJob() + Dispatchers.Default),
        )
    }

    override fun onCreate() {
        super.onCreate()
        repository.cleanUp()
    }
}
