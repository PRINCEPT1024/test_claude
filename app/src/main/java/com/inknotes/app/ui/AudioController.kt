package com.inknotes.app.ui

import android.Manifest
import android.content.pm.PackageManager
import android.media.MediaPlayer
import android.os.Build
import android.text.format.DateFormat
import android.view.View
import android.widget.SeekBar
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import com.inknotes.app.R
import com.inknotes.app.audio.RecordingService
import com.inknotes.app.canvas.NoteCanvasView
import com.inknotes.app.data.NoteRepository
import com.inknotes.app.model.AudioSync
import com.inknotes.app.model.NoteDocument
import com.inknotes.app.model.Recording
import com.inknotes.app.model.newId
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Date

/**
 * Recording and playback in the editor. While recording, every stroke is stamped with the
 * moment it was written. When a recording is open, the note shows what had been written at
 * the playback position (the rest is faded), and tapping writing jumps to when it was written.
 *
 * Create in onCreate (it registers a permission request).
 */
class AudioController(
    private val activity: AppCompatActivity,
    private val repo: NoteRepository,
    private val canvas: NoteCanvasView,
    private val doc: () -> NoteDocument?,
    /** The note's recordings changed: save. */
    private val onChanged: () -> Unit,
    /** Recording started or stopped (to update the toolbar). */
    private val onRecordingChanged: () -> Unit,
) {
    private val bar: View = activity.findViewById(R.id.audio_bar)
    private val playButton: MaterialButton = activity.findViewById(R.id.audio_play)
    private val recDot: View = activity.findViewById(R.id.audio_rec_dot)
    private val timeView: TextView = activity.findViewById(R.id.audio_time)
    private val seek: SeekBar = activity.findViewById(R.id.audio_seek)
    private val recLabel: TextView = activity.findViewById(R.id.audio_rec_label)
    private val speedButton: MaterialButton = activity.findViewById(R.id.audio_speed)
    private val listButton: MaterialButton = activity.findViewById(R.id.audio_list)
    private val stopButton: MaterialButton = activity.findViewById(R.id.audio_stop)
    private val closeButton: MaterialButton = activity.findViewById(R.id.audio_close)

    private var player: MediaPlayer? = null
    private var playing: Recording? = null
    private var speedIndex = 0
    private var ticker: Job? = null
    private var userSeeking = false

    private val permission = activity.registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        if (result[Manifest.permission.RECORD_AUDIO] == true) startRecording()
        else snack(activity.getString(R.string.rec_permission_needed))
    }

    /** True while this note is being recorded. */
    val isRecording: Boolean
        get() {
            val d = doc() ?: return false
            return RecordingService.state.value?.noteId == d.id
        }

    init {
        playButton.setOnClickListener { togglePlay() }
        stopButton.setOnClickListener { RecordingService.stop(activity) }
        closeButton.setOnClickListener { closePlayer() }
        listButton.setOnClickListener { showRecordings() }
        speedButton.setOnClickListener {
            speedIndex = (speedIndex + 1) % SPEEDS.size
            applySpeed()
        }
        seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar, progress: Int, fromUser: Boolean) {
                if (fromUser) showPosition(progress.toLong())
            }
            override fun onStartTrackingTouch(sb: SeekBar) { userSeeking = true }
            override fun onStopTrackingTouch(sb: SeekBar) {
                userSeeking = false
                player?.seekTo(sb.progress)
                refreshFade(sb.progress.toLong())
            }
        })
        canvas.audioClock = { doc()?.let { RecordingService.markNow(it.id) } }
        activity.lifecycleScope.launch {
            activity.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch { RecordingService.state.collect { onRecordingState(it) } }
                launch { RecordingService.finished.collect { it?.let(::onFinished) } }
            }
        }
    }

    // ------------------------------------------------------------------ recording

    fun toggleRecording() {
        if (isRecording) {
            RecordingService.stop(activity)
            return
        }
        val other = RecordingService.state.value
        if (other != null) {
            snack(activity.getString(R.string.rec_other_note))
            return
        }
        val needed = buildList {
            add(Manifest.permission.RECORD_AUDIO)
            if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
        }.filter { ContextCompat.checkSelfPermission(activity, it) != PackageManager.PERMISSION_GRANTED }
        if (Manifest.permission.RECORD_AUDIO in needed) permission.launch(needed.toTypedArray())
        else startRecording()
    }

    private fun startRecording() {
        val d = doc() ?: return
        closePlayer()
        val id = newId()
        val rec = Recording(id, "$id.m4a", System.currentTimeMillis(), 0L)
        d.recordings += rec
        onChanged()
        RecordingService.start(activity, d.id, id, repo.audioFile(d.id, rec.fileName))
        // If it fails to start, the service reports why and nothing is recorded.
        activity.lifecycleScope.launch {
            delay(1500)
            RecordingService.takeError()?.let {
                removeRecording(rec, deleteFile = true)
                snack(activity.getString(R.string.rec_failed))
            }
        }
    }

    private fun onRecordingState(active: RecordingService.Active?) {
        val d = doc()
        val mine = active != null && d != null && active.noteId == d.id
        if (mine) {
            // Opened while already recording (e.g. from the notification).
            if (d!!.recording(active!!.recordingId) == null) {
                d.recordings += Recording(active.recordingId, active.file.name, active.startedAt, 0L)
                onChanged()
            }
            showRecordingBar()
        } else if (playing == null) {
            bar.isVisible = false
            ticker?.cancel()
        }
        onRecordingChanged()
    }

    private fun onFinished(f: RecordingService.Finished) {
        val d = doc() ?: return
        if (f.noteId != d.id) return
        val rec = d.recording(f.recordingId) ?: return
        if (!f.ok || AudioSync.isTrivial(rec.copy(durationMs = f.durationMs))) {
            removeRecording(rec, deleteFile = true)
            if (!f.ok) snack(activity.getString(R.string.rec_failed))
            return
        }
        if (rec.durationMs != f.durationMs) {
            replace(rec, rec.copy(durationMs = f.durationMs))
            onChanged()
            snack(activity.getString(R.string.rec_saved, AudioSync.formatTime(f.durationMs)))
        }
    }

    private fun showRecordingBar() {
        bar.isVisible = true
        playButton.isVisible = false
        seek.isVisible = false
        speedButton.isVisible = false
        listButton.isVisible = false
        closeButton.isVisible = false
        recDot.isVisible = true
        recLabel.isVisible = true
        stopButton.isVisible = true
        ticker?.cancel()
        ticker = activity.lifecycleScope.launch {
            while (isActive) {
                val a = RecordingService.state.value ?: break
                timeView.text = AudioSync.formatTime(a.elapsedMs)
                recDot.alpha = if ((a.elapsedMs / 600) % 2 == 0L) 1f else 0.25f
                delay(300)
            }
        }
    }

    // ------------------------------------------------------------------ playback

    /** Open [rec] at [fromMs] and play. */
    fun play(rec: Recording, fromMs: Long = 0L) {
        val d = doc() ?: return
        if (isRecording) return
        if (playing?.id != rec.id) {
            releasePlayer()
            val file = repo.audioFile(d.id, rec.fileName)
            val mp = MediaPlayer()
            try {
                mp.setDataSource(file.absolutePath)
                mp.prepare()
            } catch (e: Exception) {
                mp.release()
                snack(activity.getString(R.string.audio_missing))
                return
            }
            mp.setOnCompletionListener { updatePlayIcon(); refreshFade(Long.MAX_VALUE) }
            player = mp
            playing = rec
            if (rec.durationMs <= 0L && mp.duration > 0) {
                replace(rec, rec.copy(durationMs = mp.duration.toLong()))
                playing = d.recording(rec.id)
                onChanged()
            }
            seek.max = mp.duration.coerceAtLeast(1)
        }
        val mp = player ?: return
        mp.seekTo(fromMs.coerceIn(0L, mp.duration.toLong()).toInt())
        mp.start()
        applySpeed()
        showPlayerBar()
    }

    private fun togglePlay() {
        val mp = player ?: return
        if (mp.isPlaying) mp.pause()
        else {
            if (mp.currentPosition >= mp.duration - 200) mp.seekTo(0)
            mp.start()
            applySpeed()
        }
        updatePlayIcon()
    }

    private fun applySpeed() {
        speedButton.text = SPEED_LABELS[speedIndex]
        val mp = player ?: return
        if (!mp.isPlaying) return // setting params on a paused player would start it
        runCatching { mp.playbackParams = mp.playbackParams.setSpeed(SPEEDS[speedIndex]) }
    }

    private fun showPlayerBar() {
        bar.isVisible = true
        playButton.isVisible = true
        seek.isVisible = true
        speedButton.isVisible = true
        listButton.isVisible = true
        closeButton.isVisible = true
        recDot.isVisible = false
        recLabel.isVisible = false
        stopButton.isVisible = false
        canvas.audioTapMode = true
        updatePlayIcon()
        ticker?.cancel()
        ticker = activity.lifecycleScope.launch {
            var lastFadeAt = -1L
            while (isActive) {
                val mp = player ?: break
                val pos = mp.currentPosition.toLong()
                if (!userSeeking) {
                    seek.progress = pos.toInt()
                    showPosition(pos)
                }
                if (mp.isPlaying && kotlin.math.abs(pos - lastFadeAt) >= 250) {
                    refreshFade(pos)
                    lastFadeAt = pos
                }
                updatePlayIcon()
                delay(150)
            }
        }
    }

    private fun showPosition(pos: Long) {
        val total = playing?.durationMs?.takeIf { it > 0 } ?: player?.duration?.toLong() ?: 0L
        timeView.text = activity.getString(R.string.audio_position, AudioSync.formatTime(pos), AudioSync.formatTime(total))
    }

    private fun refreshFade(pos: Long) {
        val d = doc() ?: return
        val rec = playing ?: return
        canvas.setFadedStrokes(AudioSync.writtenAfter(d, rec.id, pos))
    }

    private fun updatePlayIcon() {
        val isPlaying = player?.isPlaying == true
        playButton.setIconResource(if (isPlaying) R.drawable.ic_pause else R.drawable.ic_play)
        playButton.contentDescription = activity.getString(if (isPlaying) R.string.audio_pause else R.string.audio_play)
    }

    fun closePlayer() {
        releasePlayer()
        canvas.audioTapMode = false
        canvas.setFadedStrokes(emptySet())
        if (!isRecording) {
            ticker?.cancel()
            bar.isVisible = false
        }
    }

    private fun releasePlayer() {
        player?.let { runCatching { it.stop() }; it.release() }
        player = null
        playing = null
    }

    /** A tap in listening mode: play from when the writing under it was made. */
    fun onTap(x: Float, y: Float, radius: Float) {
        val d = doc() ?: return
        val mark = AudioSync.markAt(d, x, y, radius)
        if (mark == null) {
            snack(activity.getString(R.string.audio_tap_hint))
            return
        }
        val rec = d.recording(mark.recordingId) ?: return
        play(rec, AudioSync.seekFor(mark))
    }

    // ------------------------------------------------------------------ list

    fun showRecordings() {
        val d = doc() ?: return
        val recs = d.recordings.filter { it.id != RecordingService.state.value?.recordingId }
        if (recs.isEmpty()) {
            snack(activity.getString(R.string.no_recordings))
            return
        }
        val labels = recs.mapIndexed { i, r -> label(i, r) }.toTypedArray()
        MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.recordings)
            .setItems(labels) { _, which -> recordingMenu(recs[which], labels[which]) }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun label(index: Int, r: Recording): String {
        val date = Date(r.startedAt)
        val whenText = DateFormat.getMediumDateFormat(activity).format(date) + " " + DateFormat.getTimeFormat(activity).format(date)
        val length = if (r.durationMs > 0) " · " + AudioSync.formatTime(r.durationMs) else ""
        return activity.getString(R.string.recording_n, index + 1) + " — " + whenText + length
    }

    private fun recordingMenu(r: Recording, title: String) {
        MaterialAlertDialogBuilder(activity)
            .setTitle(title)
            .setItems(arrayOf(activity.getString(R.string.audio_play), activity.getString(R.string.delete))) { _, which ->
                if (which == 0) play(r) else confirmDelete(r)
            }
            .show()
    }

    private fun confirmDelete(r: Recording) {
        MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.delete_recording_title)
            .setMessage(R.string.delete_recording_message)
            .setPositiveButton(R.string.delete) { _, _ ->
                if (playing?.id == r.id) closePlayer()
                removeRecording(r, deleteFile = true)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun removeRecording(r: Recording, deleteFile: Boolean) {
        val d = doc() ?: return
        if (!d.recordings.removeAll { it.id == r.id }) return
        onChanged()
        if (deleteFile) activity.lifecycleScope.launch { withContext(repo.dispatcher) { repo.deleteAudio(d.id, r.fileName) } }
    }

    private fun replace(old: Recording, new: Recording) {
        val d = doc() ?: return
        val i = d.recordings.indexOfFirst { it.id == old.id }
        if (i >= 0) d.recordings[i] = new
    }

    private fun snack(text: String) {
        Snackbar.make(canvas, text, Snackbar.LENGTH_LONG).show()
    }

    /** The editor is closing: stop recording this note and free the player. */
    fun release(finishing: Boolean) {
        if (finishing && isRecording) RecordingService.stop(activity)
        releasePlayer()
        canvas.audioClock = null
    }

    companion object {
        private val SPEEDS = floatArrayOf(1f, 1.25f, 1.5f, 2f, 0.75f)
        private val SPEED_LABELS = arrayOf("1×", "1.25×", "1.5×", "2×", "0.75×")
    }
}
