package com.inknotes.app.audio

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.MediaRecorder
import kotlinx.coroutines.launch
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.inknotes.app.R
import com.inknotes.app.model.AudioMark
import com.inknotes.app.ui.EditorActivity
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File

/**
 * Records audio for a note in the foreground, so a lecture keeps recording with the screen
 * off or while another app is open. The editor watches [state]; strokes written meanwhile are
 * stamped with [markNow].
 */
class RecordingService : Service() {

    /** A recording in progress. [startedElapsed] is SystemClock.elapsedRealtime() at the start. */
    data class Active(
        val noteId: String,
        val recordingId: String,
        val file: File,
        val startedAt: Long,
        val startedElapsed: Long,
    ) {
        val elapsedMs: Long get() = SystemClock.elapsedRealtime() - startedElapsed
    }

    /** How a recording ended (for the editor to store its length). */
    data class Finished(val noteId: String, val recordingId: String, val durationMs: Long, val ok: Boolean)

    private var recorder: MediaRecorder? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                val noteId = intent.getStringExtra(EXTRA_NOTE) ?: return stopEverything()
                val recId = intent.getStringExtra(EXTRA_REC) ?: return stopEverything()
                val path = intent.getStringExtra(EXTRA_FILE) ?: return stopEverything()
                if (_state.value != null) return START_NOT_STICKY
                begin(noteId, recId, File(path))
            }
            ACTION_STOP -> return stopEverything()
            else -> if (_state.value == null) return stopEverything()
        }
        return START_NOT_STICKY
    }

    private fun begin(noteId: String, recId: String, file: File) {
        val notification = buildNotification(noteId)
        try {
            ServiceCompat.startForeground(
                this, NOTIFICATION_ID, notification,
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0,
            )
        } catch (e: Exception) {
            _lastError.value = e.message ?: "foreground"
            stopEverything()
            return
        }
        file.parentFile?.mkdirs()
        val r = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) MediaRecorder(this) else @Suppress("DEPRECATION") MediaRecorder()
        try {
            r.setAudioSource(MediaRecorder.AudioSource.MIC)
            r.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            r.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            r.setAudioChannels(1)
            r.setAudioSamplingRate(44_100)
            r.setAudioEncodingBitRate(64_000)
            r.setOutputFile(file.absolutePath)
            r.prepare()
            r.start()
        } catch (e: Exception) {
            runCatching { r.release() }
            file.delete()
            _lastError.value = e.message ?: "recorder"
            stopEverything()
            return
        }
        recorder = r
        _state.value = Active(noteId, recId, file, System.currentTimeMillis(), SystemClock.elapsedRealtime())
    }

    private fun stopEverything(): Int {
        val active = _state.value
        val r = recorder
        recorder = null
        var ok = false
        if (r != null) {
            ok = runCatching { r.stop() }.isSuccess
            runCatching { r.release() }
        }
        if (active != null) {
            if (!ok) active.file.delete()
            _finished.value = Finished(active.noteId, active.recordingId, active.elapsedMs, ok)
            // A recording in a protected note is written in the clear while recording; seal it now
            // (or, if its key is locked by then, the next time the note is opened).
            if (ok) {
                val repo = com.inknotes.app.data.NoteRepository.get(this)
                repo.appScope.launch { runCatching { repo.secure(active.noteId) } }
            }
        }
        _state.value = null
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        if (recorder != null) stopEverything()
        super.onDestroy()
    }

    private fun buildNotification(noteId: String): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL, getString(R.string.rec_channel), NotificationManager.IMPORTANCE_LOW),
            )
        }
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val open = PendingIntent.getActivity(
            this, 0, EditorActivity.intent(this, noteId).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), flags,
        )
        val stop = PendingIntent.getService(this, 1, Intent(this, RecordingService::class.java).setAction(ACTION_STOP), flags)
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_mic)
            .setContentTitle(getString(R.string.rec_notification_title))
            .setContentText(getString(R.string.rec_notification_text))
            .setUsesChronometer(true)
            .setWhen(System.currentTimeMillis())
            .setShowWhen(true)
            .setOngoing(true)
            .setContentIntent(open)
            .addAction(R.drawable.ic_stop, getString(R.string.rec_stop), stop)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }

    companion object {
        private const val ACTION_START = "com.inknotes.app.audio.START"
        private const val ACTION_STOP = "com.inknotes.app.audio.STOP"
        private const val EXTRA_NOTE = "note"
        private const val EXTRA_REC = "rec"
        private const val EXTRA_FILE = "file"
        private const val CHANNEL = "recording"
        private const val NOTIFICATION_ID = 41

        private val _state = MutableStateFlow<Active?>(null)
        /** The recording in progress, if any. */
        val state: StateFlow<Active?> = _state

        private val _finished = MutableStateFlow<Finished?>(null)
        /** The most recent recording that ended. */
        val finished: StateFlow<Finished?> = _finished

        private val _lastError = MutableStateFlow<String?>(null)
        /** Why the last recording couldn't start (cleared when read with [takeError]). */
        val lastError: StateFlow<String?> = _lastError

        fun takeError(): String? = _lastError.value.also { _lastError.value = null }

        fun start(context: Context, noteId: String, recordingId: String, file: File) {
            val i = Intent(context, RecordingService::class.java)
                .setAction(ACTION_START)
                .putExtra(EXTRA_NOTE, noteId)
                .putExtra(EXTRA_REC, recordingId)
                .putExtra(EXTRA_FILE, file.absolutePath)
            ContextCompat.startForegroundService(context, i)
        }

        fun stop(context: Context) {
            if (_state.value == null) return
            context.startService(Intent(context, RecordingService::class.java).setAction(ACTION_STOP))
        }

        /** The moment to stamp on a stroke written now in [noteId], or null if not recording it. */
        fun markNow(noteId: String): AudioMark? {
            val a = _state.value ?: return null
            if (a.noteId != noteId) return null
            return AudioMark(a.recordingId, a.elapsedMs)
        }
    }
}
