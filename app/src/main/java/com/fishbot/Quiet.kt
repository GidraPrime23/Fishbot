package com.fishbot

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.MediaStore

/** p115: бывшие пустые catch. Каждое место пишется один раз за запуск в Download/fishbot_quiet_<время>.txt, только при включённых логах. */
object Quiet {
    @Volatile var app: Context? = null
    private val seen = HashSet<String>()
    private val text = StringBuilder()
    private var uri: Uri? = null

    fun note(where: String, e: Throwable) {
        val c = app ?: return
        val all: String
        synchronized(this) {
            if (seen.size >= 60 || !seen.add(where)) return
            text.append(System.currentTimeMillis()).append(' ').append(where).append(' ').append(e.toString()).append('\n')
            all = text.toString()
        }
        Thread { save(c, all) }.also { it.isDaemon = true }.start()
    }

    @Synchronized
    private fun save(c: Context, all: String) {
        try {
            if (Build.VERSION.SDK_INT < 29) return
            if (!c.getSharedPreferences("fishbot", Context.MODE_PRIVATE).getBoolean("logs", false)) return
            val u = uri ?: c.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, "fishbot_quiet_" + System.currentTimeMillis() + ".txt")
                put(MediaStore.MediaColumns.MIME_TYPE, "text/plain")
                put(MediaStore.MediaColumns.RELATIVE_PATH, "Download")
            }) ?: return
            uri = u
            c.contentResolver.openOutputStream(u, "wt")?.use { it.write(all.toByteArray()) }
        } catch (e: Throwable) {
            android.util.Log.w("FishBot", "quiet", e)
        }
    }
}
