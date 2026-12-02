package org.atrixx.node.core

import android.content.Context
import java.io.File

/** All on-disk locations. Everything lives in app-private storage. */
class Paths(context: Context) {
    val root: File = context.filesDir
    val servers = File(root, "servers").apply { mkdirs() }
    val runtimes = File(root, "runtimes").apply { mkdirs() }
    val bin = File(root, "bin").apply { mkdirs() }
    val tunnels = File(root, "tunnels").apply { mkdirs() }
    val tmp = File(context.cacheDir, "tmp").apply { mkdirs() }
    val downloads = File(context.cacheDir, "downloads").apply { mkdirs() }
    val backups: File = File(context.getExternalFilesDir(null) ?: root, "backups").apply { mkdirs() }

    fun server(id: String) = File(servers, id)
}
