package com.keepplus.app.reminders

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.keepplus.app.KeepPlusApp
import com.keepplus.app.MainActivity
import com.keepplus.app.R
import com.keepplus.app.data.FullNote
import com.keepplus.app.data.NoteRepository
import com.keepplus.app.data.Repeat
import com.keepplus.app.text.Checklist
import com.keepplus.app.text.WikiLinks
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.Instant
import java.time.ZoneId

object ReminderTimes {
    /** The first repeat after [now]. As in calendars, a month without that day is skipped. */
    fun next(at: Long, repeat: Repeat, now: Long, zone: ZoneId = ZoneId.systemDefault()): Long? {
        if (repeat == Repeat.None) return null
        val start = Instant.ofEpochMilli(at).atZone(zone)
        return generateSequence(1L) { it + 1 }.map { n ->
            when (repeat) {
                Repeat.Daily -> start.plusDays(n)
                Repeat.Weekly -> start.plusWeeks(n)
                Repeat.Monthly -> start.plusMonths(n)
                else -> start.plusYears(n)
            }
        }.filter { repeat == Repeat.Daily || repeat == Repeat.Weekly || it.dayOfMonth == start.dayOfMonth }
            .map { it.toInstant().toEpochMilli() }.first { it > now }
    }
}

/** Shows reminders that are due and sets one alarm for the next. */
class Reminders(private val context: Context, private val repository: NoteRepository) {
    private val lock = Mutex()
    private val alarms = context.getSystemService(AlarmManager::class.java)

    fun watch(scope: CoroutineScope) = scope.launch {
        repository.notes.filterNotNull()
            .map { all -> all.filter { it.isWaiting() }.map { it.note.id to it.note.reminderAt } }
            .distinctUntilChanged().collect { refresh() }
    }

    private fun FullNote.isWaiting() =
        note.trashedAt == null && note.reminderAt != null && note.reminderAt != note.reminderNotified

    suspend fun refresh() = lock.withLock {
        val now = System.currentTimeMillis()
        val dao = repository.dao
        val waiting = repository.locked { dao.fullNotes() }.filter { it.isWaiting() }
        val (due, later) = waiting.partition { it.note.reminderAt!! <= now }
        var next = later.minOfOrNull { it.note.reminderAt!! }
        for (item in due) {
            val note = item.note
            show(item)
            val again = ReminderTimes.next(note.reminderAt!!, note.reminderRepeat, now)
            if (again != null && (next == null || again < next)) next = again
            repository.locked {
                // Skip if the user changed the reminder in the meantime.
                if (dao.note(note.id)?.reminderAt == note.reminderAt) {
                    dao.setReminder(note.id, again ?: note.reminderAt, note.reminderRepeat, if (again == null) note.reminderAt else null)
                }
            }
        }
        setAlarm(next)
    }

    fun canBeExact() = Build.VERSION.SDK_INT < 31 || alarms.canScheduleExactAlarms()

    @SuppressLint("MissingPermission") // canBeExact checks.
    private fun setAlarm(at: Long?) {
        val intent = PendingIntent.getBroadcast(
            context, 0, Intent(context, ReminderReceiver::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        when {
            at == null -> alarms.cancel(intent)
            canBeExact() -> alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, intent)
            else -> alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, intent)
        }
    }

    private fun show(item: FullNote) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        val manager = NotificationManagerCompat.from(context)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "Reminders", NotificationManager.IMPORTANCE_HIGH))
        val note = item.note
        val text = if (note.isChecklist) Checklist.decode(note.body).filter { !it.checked }.joinToString("\n") { "• " + it.text } else note.body
        val shown = WikiLinks.render(text).text.trim().take(1000)
        val open = Intent(context, MainActivity::class.java).setAction(Intent.ACTION_VIEW)
            .setData(Uri.parse("keepplus:note/${note.id}")).putExtra(MainActivity.EXTRA_NOTE, note.id)
            .setFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val snooze = Intent(context, ReminderReceiver::class.java).setAction(ReminderReceiver.SNOOZE)
            .setData(Uri.parse("keepplus:snooze/${note.id}")).putExtra(MainActivity.EXTRA_NOTE, note.id)
        val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        manager.notify(
            note.id.toInt(),
            NotificationCompat.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(note.title.ifBlank { "Reminder" })
                .setContentText(shown.lineSequence().firstOrNull())
                .setStyle(NotificationCompat.BigTextStyle().bigText(shown))
                .setCategory(NotificationCompat.CATEGORY_REMINDER)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setAutoCancel(true)
                .setContentIntent(PendingIntent.getActivity(context, 0, open, flags))
                // Snoozing a repeating reminder would shift the whole series.
                .apply { if (note.reminderRepeat == Repeat.None) addAction(0, "Snooze 1 hour", PendingIntent.getBroadcast(context, 0, snooze, flags)) }
                .build(),
        )
    }

    fun snooze(noteId: Long) {
        NotificationManagerCompat.from(context).cancel(noteId.toInt())
        repository.setReminder(noteId, System.currentTimeMillis() + 60 * 60 * 1000, Repeat.None)
    }

    private companion object {
        const val CHANNEL = "reminders"
    }
}

/** Wakes for the next alarm, for a snooze, and after events that clear or shift alarms. */
class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext as KeepPlusApp
        val pending = goAsync()
        app.scope.launch {
            try {
                if (intent.action == SNOOZE) app.reminders.snooze(intent.getLongExtra(MainActivity.EXTRA_NOTE, 0))
                app.reminders.refresh()
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        const val SNOOZE = "com.keepplus.app.SNOOZE"
    }
}
