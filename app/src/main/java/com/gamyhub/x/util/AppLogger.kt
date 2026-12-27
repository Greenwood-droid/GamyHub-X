package com.gamyhub.x.util

import android.content.Context
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Logger léger persistant dans filesDir/gamyhub_debug.log (rotation automatique ~200 Ko).
 * Capture aussi les crashs non interceptés afin de diagnostiquer facilement sur Bliss OS / Android.
 */
object AppLogger {

    private const val FILE_NAME = "gamyhub_debug.log"
    private const val MAX_BYTES = 200_000L

    private var logFile: File? = null
    private val timeFmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)

    @Synchronized
    fun init(context: Context) {
        if (logFile == null) {
            logFile = File(context.applicationContext.filesDir, FILE_NAME)
        }
        installCrashHandler()
        i("App", "GamyHub X logger initialized")
    }

    private fun installCrashHandler() {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            e("CRASH", "Uncaught exception on thread ${thread.name}", throwable)
            previous?.uncaughtException(thread, throwable)
        }
    }

    fun i(tag: String, msg: String) = write("INFO", tag, msg, null)
    fun w(tag: String, msg: String) = write("WARN", tag, msg, null)
    fun e(tag: String, msg: String, t: Throwable? = null) = write("ERROR", tag, msg, t)

    @Synchronized
    private fun write(level: String, tag: String, msg: String, t: Throwable?) {
        val file = logFile ?: return
        runCatching {
            if (file.exists() && file.length() > MAX_BYTES) {
                val tail = file.readText(Charsets.UTF_8).takeLast(100_000)
                file.writeText("--- log rotated ---\n$tail", Charsets.UTF_8)
            }
            val ts = timeFmt.format(Date())
            val sb = StringBuilder()
            sb.append("[$ts] [$level] [$tag] $msg\n")
            if (t != null) {
                sb.append(t.stackTraceToString()).append('\n')
            }
            file.appendText(sb.toString(), Charsets.UTF_8)
        }
    }

    @Synchronized
    fun readAll(): String {
        val file = logFile ?: return "(logger not initialized)"
        if (!file.exists()) return "(empty log)"
        return runCatching { file.readText(Charsets.UTF_8) }
            .getOrElse { "(failed to read log: ${it.message})" }
    }

    @Synchronized
    fun clear() {
        val file = logFile ?: return
        runCatching {
            file.writeText("", Charsets.UTF_8)
            i("App", "Log cleared by user")
        }
    }
}
