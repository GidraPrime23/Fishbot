package com.fishbot

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.MediaStore

/** p87: события цикла (пауза, заброс, ожидание поклёвки, подсечка) в fishbot_cycle.csv (папка «Загрузки»). События копятся в памяти, пишутся пачкой вне мини-игры. Пишет только при включённых логах; ошибки молча игнорируются. */
object CycleLog {
    private const val NAME = "fishbot_cycle.csv"
    private const val HEADER = "ts_ms,mono_ms,event,info\n"
    private val buf = StringBuilder()
    private var uri: Uri? = null

    @Synchronized
    fun ev(mono: Long, event: String, info: String) {
        if (buf.length > 20000) return
        buf.append(System.currentTimeMillis()).append(',').append(mono).append(',')
            .append(event).append(',').append(info.replace(',', ';')).append('\n')
    }

    @Synchronized
    fun flush(ctx: Context) {
        if (buf.isEmpty()) return
        val text = buf.toString()
        buf.setLength(0)
        if (Build.VERSION.SDK_INT < 29) return
        try {
            if (!ctx.getSharedPreferences("fishbot", Context.MODE_PRIVATE).getBoolean("logs", false)) return
        } catch (e: Throwable) { return }
        for (attempt in 0..1) {
            try {
                var u = uri
                var fresh = false
                if (u == null) {
                    u = if (attempt == 0) find(ctx) else null
                    if (u == null) {
                        val cv = ContentValues()
                        cv.put(MediaStore.MediaColumns.DISPLAY_NAME, NAME)
                        cv.put(MediaStore.MediaColumns.MIME_TYPE, "text/csv")
                        cv.put(MediaStore.MediaColumns.RELATIVE_PATH, "Download")
                        u = ctx.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv)
                        fresh = true
                    }
                    uri = u
                }
                if (u == null) return
                val os = ctx.contentResolver.openOutputStream(u, "wa")
                if (os == null) { uri = null; continue }
                os.use {
                    if (fresh) it.write(HEADER.toByteArray())
                    it.write(text.toByteArray())
                }
                return
            } catch (e: Throwable) {
                uri = null
            }
        }
    }

    private fun find(ctx: Context): Uri? {
        val base = MediaStore.Downloads.EXTERNAL_CONTENT_URI
        ctx.contentResolver.query(
            base,
            arrayOf(MediaStore.MediaColumns._ID),
            MediaStore.MediaColumns.DISPLAY_NAME + "=?",
            arrayOf(NAME),
            null
        )?.use { c ->
            if (c.moveToFirst()) return ContentUris.withAppendedId(base, c.getLong(0))
        }
        return null
    }
}
