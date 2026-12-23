package com.fishbot

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.widget.Toast

object CrashGuard {
    @Volatile private var installed = false

    @Volatile private var dumps = 0   // p94

    /** p94: стек необработанной ошибки в Download/fishbot_crash_<время>.txt; только при включённых логах, не больше 5 за запуск. */
    private fun dump(app: Context, t: Thread, e: Throwable) {
        try {
            if (dumps >= 5) return
            dumps++
            if (Build.VERSION.SDK_INT < 29) return
            if (!app.getSharedPreferences("fishbot", Context.MODE_PRIVATE).getBoolean("logs", false)) return
            val sw = java.io.StringWriter()
            e.printStackTrace(java.io.PrintWriter(sw))
            val text = "time=" + System.currentTimeMillis() + "\nthread=" + t.name + "\nmodel=" + Build.MODEL + "\nsdk=" + Build.VERSION.SDK_INT + "\n\n" + sw.toString()
            val cv = ContentValues()
            cv.put(MediaStore.MediaColumns.DISPLAY_NAME, "fishbot_crash_" + System.currentTimeMillis() + ".txt")
            cv.put(MediaStore.MediaColumns.MIME_TYPE, "text/plain")
            cv.put(MediaStore.MediaColumns.RELATIVE_PATH, "Download")
            val uri = app.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv) ?: return
            app.contentResolver.openOutputStream(uri)?.use { it.write(text.toByteArray()) }
        } catch (_: Throwable) {}
    }

    fun install(ctx: Context) {
        if (installed) return
        installed = true
        val app = ctx.applicationContext
        Quiet.app = app
        val old = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            dump(app, t, e)   // p94
            if (t == Looper.getMainLooper().thread) {
                old?.uncaughtException(t, e)
            } else {
                Handler(Looper.getMainLooper()).post {
                    try {
                        Toast.makeText(app, "FishBot ошибка: " + e, Toast.LENGTH_LONG).show()
                    } catch (_: Throwable) {}
                }
            }
        }
    }
}
