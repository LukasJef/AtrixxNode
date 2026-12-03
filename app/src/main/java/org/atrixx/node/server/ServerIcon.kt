package org.atrixx.node.server

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.File
import java.io.InputStream

/** server-icon.png must be a 64×64 PNG; any picture is center-cropped and scaled to that. */
object ServerIcon {
    fun save(input: InputStream, dest: File): Boolean = runCatching {
        val src = BitmapFactory.decodeStream(input) ?: return false
        val side = minOf(src.width, src.height)
        val square = Bitmap.createBitmap(src, (src.width - side) / 2, (src.height - side) / 2, side, side)
        val icon = Bitmap.createScaledBitmap(square, 64, 64, true)
        dest.outputStream().use { icon.compress(Bitmap.CompressFormat.PNG, 100, it) }
        true
    }.getOrDefault(false)
}
