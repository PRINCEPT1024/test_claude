package com.inknotes.app.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

/**
 * Daily automatic backup into one file the user picked once (for example in Google Drive,
 * through the system file picker, so no Google sign-in setup is needed). The file is
 * overwritten with a fresh backup whenever something changed since the last one.
 */
object AutoBackup {
    private const val PREFS = "backup"
    private const val KEY_URI = "uri"
    private const val KEY_LAST = "last_at"
    private const val KEY_ERROR = "last_error"
    private const val WORK = "auto-backup"

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun target(context: Context): Uri? = prefs(context).getString(KEY_URI, null)?.let(Uri::parse)
    fun lastBackupAt(context: Context): Long = prefs(context).getLong(KEY_LAST, 0L)
    fun lastError(context: Context): String? = prefs(context).getString(KEY_ERROR, null)

    /** Turn it on, backing up into [uri] (from ACTION_CREATE_DOCUMENT), and back up now. */
    fun enable(context: Context, uri: Uri) {
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        runCatching { context.contentResolver.takePersistableUriPermission(uri, flags) }
        prefs(context).edit().putString(KEY_URI, uri.toString()).putLong(KEY_LAST, 0L).remove(KEY_ERROR).apply()
        val wm = WorkManager.getInstance(context)
        val constraints = Constraints.Builder().setRequiresBatteryNotLow(true).build()
        wm.enqueueUniquePeriodicWork(
            WORK, ExistingPeriodicWorkPolicy.UPDATE,
            PeriodicWorkRequestBuilder<Worker>(1, TimeUnit.DAYS).setConstraints(constraints).build(),
        )
        wm.enqueue(OneTimeWorkRequestBuilder<Worker>().build())
    }

    fun disable(context: Context) {
        val uri = target(context)
        WorkManager.getInstance(context).cancelUniqueWork(WORK)
        prefs(context).edit().remove(KEY_URI).remove(KEY_ERROR).apply()
        if (uri != null) {
            runCatching {
                context.contentResolver.releasePersistableUriPermission(
                    uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                )
            }
        }
    }

    /** Write a backup to [uri] now. Returns the number of notes. Call off the main thread. */
    fun writeTo(context: Context, uri: Uri): Int {
        val repo = NoteRepository.get(context)
        val resolver = context.contentResolver
        // "wt" truncates; some providers only know "w".
        val out = runCatching { resolver.openOutputStream(uri, "wt") }.getOrNull()
            ?: resolver.openOutputStream(uri, "w")
            ?: error("Can't write the backup file")
        return out.use { repo.writeBackup(it) }
    }

    class Worker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
        override suspend fun doWork(): Result {
            val ctx = applicationContext
            val uri = target(ctx) ?: return Result.success()
            val repo = NoteRepository.get(ctx)
            return withContext(repo.dispatcher) {
                val last = lastBackupAt(ctx)
                if (last > 0 && repo.lastChangeTime() <= last) return@withContext Result.success()
                runCatching { writeTo(ctx, uri) }.fold(
                    onSuccess = {
                        prefs(ctx).edit().putLong(KEY_LAST, System.currentTimeMillis()).remove(KEY_ERROR).apply()
                        Result.success()
                    },
                    onFailure = { e ->
                        prefs(ctx).edit().putString(KEY_ERROR, e.message ?: e.javaClass.simpleName).apply()
                        if (runAttemptCount < 3) Result.retry() else Result.failure()
                    },
                )
            }
        }
    }
}
