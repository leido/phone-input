// SPDX-License-Identifier: GPL-3.0-or-later
package dev.phoneinput

import android.content.Context
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * A line-per-event log in `files/diag/app.log`, for debug builds only: some
 * phones (HyperOS) filter logcat to nothing, and this file can still be read
 * with `adb shell run-as dev.phoneinput cat files/diag/app.log`.
 */
object DebugLog {
    @Volatile private var file: File? = null
    private val lock = Any()
    private val format = SimpleDateFormat("HH:mm:ss.SSS", Locale.ROOT)

    fun init(context: Context) {
        if (!BuildConfig.DEBUG) return
        file = context.filesDir.resolve("diag").apply { mkdirs() }.resolve("app.log")
    }

    fun log(message: String) {
        if (!BuildConfig.DEBUG) return
        val f = file ?: return
        runCatching {
            synchronized(lock) {
                // Keep it small: start over rather than fill the phone.
                if (f.length() > 512 * 1024) f.writeText("")
                f.appendText("${format.format(Date())} $message\n")
            }
        }
    }
}
