package com.inknotes.app.canvas

import android.graphics.Path
import com.inknotes.app.model.CropMask
import com.inknotes.app.model.CropShape

/** Outlines of crop masks, in the picture's unit square (transform them to place them). */
object CropPaths {

    fun build(mask: CropMask, out: Path) {
        out.rewind()
        val b = mask.bounds
        when (mask.shape) {
            CropShape.RECT -> out.addRect(b[0], b[1], b[2], b[3], Path.Direction.CW)
            CropShape.OVAL -> out.addOval(b[0], b[1], b[2], b[3], Path.Direction.CW)
            CropShape.FREEFORM -> smoothClosed(mask.points, out)
        }
    }

    /** A closed curve through the midpoints of the outline's edges (smooths hand jitter). */
    fun smoothClosed(p: FloatArray, out: Path) {
        val n = p.size / 2
        if (n < 3) return
        fun mx(i: Int, j: Int) = (p[2 * i] + p[2 * j]) / 2f
        fun my(i: Int, j: Int) = (p[2 * i + 1] + p[2 * j + 1]) / 2f
        out.moveTo(mx(n - 1, 0), my(n - 1, 0))
        for (i in 0 until n) {
            val j = (i + 1) % n
            out.quadTo(p[2 * i], p[2 * i + 1], mx(i, j), my(i, j))
        }
        out.close()
    }
}
