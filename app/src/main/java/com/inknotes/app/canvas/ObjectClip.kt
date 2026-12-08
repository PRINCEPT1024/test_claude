package com.inknotes.app.canvas

import com.inknotes.app.model.PageObject
import com.inknotes.app.model.Stroke
import java.io.File

/**
 * A copied picture, shape or text box. [ink] is the writing on a picture (stored relative to
 * it). For a picture, [imageFile] is a private copy of its file, so pasting still works after
 * the original is deleted or in another note.
 */
class ObjectClip(val noteId: String, val obj: PageObject, val ink: List<Stroke>, val imageFile: File? = null) {

    fun withImageFile(file: File?) = ObjectClip(noteId, obj, ink, file)

    companion object {
        /** The app's clipboard for page objects (shared by every note while the app runs). */
        @Volatile
        var current: ObjectClip? = null
    }
}
