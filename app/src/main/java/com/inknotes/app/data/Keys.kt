package com.inknotes.app.data

import java.util.concurrent.ConcurrentHashMap

/**
 * Encryption keys unlocked in this visit, kept in memory only: the keys of locks whose
 * password was typed (by key id), and the content keys of notes opened with them.
 *
 * [clear] wipes them when the app has been away (see [com.inknotes.app.ui.Vault]), except the
 * content keys of notes open in the editor right now ([pin]), so a note being edited can
 * still be saved; its screen asks for the password again before showing anything.
 */
object Keys {
    private val lockKeys = ConcurrentHashMap<String, ByteArray>()
    private val noteKeys = ConcurrentHashMap<String, ByteArray>()
    private val pinned = ConcurrentHashMap.newKeySet<String>()

    /** Changes whenever keys are added or wiped (to refresh what depends on them). */
    @Volatile
    var version = 0
        private set

    fun putLock(keyId: String, key: ByteArray) {
        lockKeys[keyId] = key.copyOf()
        version++
    }

    fun lock(keyId: String): ByteArray? = lockKeys[keyId]

    fun hasLock(keyId: String): Boolean = lockKeys.containsKey(keyId)

    fun note(noteId: String): ByteArray? = noteKeys[noteId]

    fun putNote(noteId: String, key: ByteArray) {
        noteKeys[noteId] = key.copyOf()
        version++
    }

    fun forgetNote(noteId: String) {
        noteKeys.remove(noteId)?.fill(0)
        version++
    }

    fun pin(noteId: String) { pinned += noteId }
    fun unpin(noteId: String) { pinned -= noteId }

    fun clear() {
        lockKeys.values.forEach { it.fill(0) }
        lockKeys.clear()
        for (id in noteKeys.keys.toList()) if (id !in pinned) noteKeys.remove(id)?.fill(0)
        version++
    }
}
