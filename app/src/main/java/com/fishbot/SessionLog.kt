package com.fishbot

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.MediaStore

const val FB_BUILD = "p122"
const val FB_PATCHES = "p79+p80+p81+p83+p84+p85+p86+p87+p88+p89+p90+p91+p92+p93+p94+p112+p122"

/** p84: одна строка на заброс в fishbot_session.csv (папка «Загрузки»). Пишет только при включённых логах; ошибки молча игнорируются. */
object SessionLog {
    private const val NAME = "fishbot_session.csv"
    private const val HEADER = "ts_ms,build,cast,var,end,stopby,dur_ms,inz_pct,blind_pct,presses,zTop_min,zTop_max,zw,sw,edge,phantom,rod_broken,zfast_pct,prog_last,prog_max,caught\n"
    private var uri: Uri? = null

    @Synchronized
    fun add(ctx: Context, line: String) {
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
                    it.write((line + "\n").toByteArray())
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
