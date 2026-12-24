package app.anre

import android.content.Context
import android.os.Build
import java.io.File

/** Отчёт о сбое остаётся на устройстве: отправить его может только сам читатель из раздела «Опции». */
object CrashLog {
    fun file(c: Context) = File(c.filesDir, "crash.txt")

    fun write(c: Context, e: Throwable) {
        runCatching { file(c).writeText("AnRe ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}), Android ${Build.VERSION.RELEASE}, ${Build.MANUFACTURER} ${Build.MODEL}\n${java.time.LocalDateTime.now()}\n\n" + e.stackTraceToString().take(200_000)) }
    }

    fun install(c: Context) {
        val next = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e -> write(c, e); next?.uncaughtException(t, e) }
    }
}
