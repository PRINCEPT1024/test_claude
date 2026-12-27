package com.inknotes.app.focus

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.inknotes.app.R
import com.inknotes.app.data.NoteRepository
import com.inknotes.app.model.Flashcard
import com.inknotes.app.model.ReviewQueue
import com.inknotes.app.model.Srs
import com.inknotes.app.ui.MainActivity
import kotlinx.coroutines.withContext
import java.util.Calendar
import java.util.concurrent.TimeUnit

/** What to look at today: flashcards that are due and notes worth re-reading. */
class Today(val dueCards: List<Flashcard>, val revisits: List<ReviewQueue.Revisit>) {
    val isEmpty: Boolean get() = dueCards.isEmpty() && revisits.isEmpty()

    companion object {
        suspend fun load(repo: NoteRepository, now: Long = System.currentTimeMillis()): Today = withContext(repo.dispatcher) {
            val notes = repo.listNotes()
            val ids = notes.map { it.id }.toSet()
            if (repo.deck().all.any { it.noteId !in ids }) repo.updateDeck { it.prune(ids) }
            val lib = repo.library()
            // Hidden, password-protected and deleted notes stay out of the review queue.
            val open = notes.filter { !lib.isNoteHidden(it.id) && !lib.isNoteProtected(it.id) && !lib.isNoteTrashed(it.id) }
            val openIds = open.map { it.id }.toSet()
            val queue = open.map { ReviewQueue.Note(it.id, it.title, it.createdAt, lib.placement(it.id).lastOpenedAt) }
            Today(Srs.dueToday(repo.deck().all.filter { it.noteId in openIds }, now), ReviewQueue.revisits(queue, now))
        }
    }
}

/** A once-a-day reminder (late afternoon) when there are flashcards or notes to review. */
object ReviewReminder {
    private const val PREFS = "focus"
    private const val KEY_ON = "review_reminder"
    private const val WORK = "review_reminder"
    private const val CHANNEL = "review_reminder"
    private const val NOTIFY_ID = 4201
    private const val HOUR = 17

    fun isOn(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_ON, false)

    fun set(context: Context, on: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_ON, on).apply()
        val wm = WorkManager.getInstance(context)
        if (!on) {
            wm.cancelUniqueWork(WORK)
            return
        }
        val now = Calendar.getInstance()
        val next = (now.clone() as Calendar).apply {
            set(Calendar.HOUR_OF_DAY, HOUR); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
            if (!after(now)) add(Calendar.DAY_OF_MONTH, 1)
        }
        wm.enqueueUniquePeriodicWork(
            WORK, ExistingPeriodicWorkPolicy.UPDATE,
            PeriodicWorkRequestBuilder<Worker>(1, TimeUnit.DAYS)
                .setInitialDelay(next.timeInMillis - now.timeInMillis, TimeUnit.MILLISECONDS)
                .build(),
        )
    }

    class Worker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
        override suspend fun doWork(): Result {
            val c = applicationContext
            if (!isOn(c)) return Result.success()
            val today = Today.load(NoteRepository.get(c))
            if (today.isEmpty) return Result.success()
            if (Build.VERSION.SDK_INT >= 33 &&
                ContextCompat.checkSelfPermission(c, android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            ) return Result.success()
            if (Build.VERSION.SDK_INT >= 26) {
                val nm = c.getSystemService(NotificationManager::class.java)
                if (nm.getNotificationChannel(CHANNEL) == null) {
                    nm.createNotificationChannel(NotificationChannel(CHANNEL, c.getString(R.string.today_channel), NotificationManager.IMPORTANCE_DEFAULT))
                }
            }
            val parts = ArrayList<String>()
            if (today.dueCards.isNotEmpty()) parts += c.resources.getQuantityString(R.plurals.today_cards, today.dueCards.size, today.dueCards.size)
            if (today.revisits.isNotEmpty()) parts += c.resources.getQuantityString(R.plurals.today_notes, today.revisits.size, today.revisits.size)
            val open = PendingIntent.getActivity(
                c, 8,
                Intent(c, MainActivity::class.java).putExtra(MainActivity.EXTRA_OPEN_TODAY, true)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            val n = NotificationCompat.Builder(c, CHANNEL)
                .setSmallIcon(R.drawable.ic_today)
                .setContentTitle(c.getString(R.string.today_reminder_title))
                .setContentText(parts.joinToString(" · "))
                .setAutoCancel(true)
                .setContentIntent(open)
                .build()
            runCatching { NotificationManagerCompat.from(c).notify(NOTIFY_ID, n) }
            return Result.success()
        }
    }
}
